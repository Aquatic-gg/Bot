package gg.aquatic.bot.reconcile

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductQueries
import gg.aquatic.bot.product.ProductRoleListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * Brings members' product and customer roles in line with the licenses. Roles are a projection of the database, so
 * nothing here is audited. State is read in one transaction; Discord is called only after it has closed. A member
 * who fails is logged and skipped, and when the state cannot be read nothing is changed at all.
 *
 * As a [ReconcileTrigger] it queues one member; [fullPass] first finishes taking retired product roles from their
 * holders, then queues everyone who holds a license or a managed role.
 */
class RoleReconciler(
    private val database: Database,
    private val licenses: LicenseStore,
    private val gateway: GuildRoleGateway,
    private val customerRoleId: Long?,
    private val grants: SubuserGrants = SubuserGrants.None,
    private val blocks: AccessBlocks = AccessBlocks.None,
    private val policies: AccessPolicyStore = AccessPolicyStore(ProductRoleListener.None),
    private val limiter: RoleChangeLimiter = RoleChangeLimiter(),
    private val now: () -> Instant = Instant::now,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : Service, ReconcileTrigger, ProductRoleListener {
    override val name: String = "role-reconciler"

    private val logger = LoggerFactory.getLogger(RoleReconciler::class.java)
    private val queue = ReconcileQueue(scope) { reconcile(it) }
    private val roleChanges = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private val moves = Mutex()

    override suspend fun start() {
        if (customerRoleId == null) logger.info("CUSTOMER_ROLE_ID is not set: license holders get their product role only")
        queue.start()
    }

    override suspend fun stop() {
        roleChanges.coroutineContext.job.cancelAndJoin()
        queue.stop()
    }

    override suspend fun enqueue(userId: Long) {
        queue.enqueue(userId)
    }

    /** Queues every license holder, every user a license is shared with and every member holding a managed role. */
    suspend fun fullPass() {
        val state = loadState()
        releaseRetired(state.retired)
        val users = LinkedHashSet(state.involvedUsers)
        val managed = DesiredRoles.managed(state, customerRoleId)
        if (managed.isNotEmpty()) {
            try {
                users += gateway.membersWithAnyRole(managed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.error("Could not list the members holding a managed role, reconciling license holders only", failure)
            }
        }
        users.forEach { queue.enqueue(it) }
        logger.info("Full role pass queued {} member(s)", users.size)
    }

    /**
     * Queues the product's license holders for the new role and takes the old one from everyone who holds it. The old
     * role stays recorded as retired until that has succeeded, so a failure or a stop leaves it to the next full pass.
     * Runs in the background so the command that changed the role is not held up by Discord's pacing.
     */
    override suspend fun roleChanged(productId: Long, oldRoleId: Long?) {
        roleChanges.launch {
            try {
                moveRole(productId, oldRoleId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.error("Could not move the role of product {} off role {}, the next full pass retries it", productId, oldRoleId, failure)
            }
        }
    }

    private suspend fun moveRole(productId: Long, oldRoleId: Long?) {
        loadState().usersOf(productId).forEach { queue.enqueue(it) }
        if (oldRoleId != null) moves.withLock { release(oldRoleId) }
    }

    /** Releases every retired role; one that fails is logged and stays retired. */
    private suspend fun releaseRetired(retired: Set<Long>) {
        for (roleId in retired) {
            try {
                moves.withLock { release(roleId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.error("Could not take retired role {} from its holders, the next full pass retries it", roleId, failure)
            }
        }
    }

    /**
     * Callers hold [moves]. Stops as soon as a product or the customer role has taken [roleId] over. Forgets the role
     * only when no holder kept it, so a removal Discord refused or failed leaves it retired for the next full pass, and
     * forgets only the retirement it started on, never a later one made while it ran.
     */
    private suspend fun release(roleId: Long) {
        val retiredAt = database.transaction { ProductQueries.retiredAt(this, roleId) }
        if (retiredAt == null) {
            logger.debug("Role {} is no longer retired, nothing to release", roleId)
            return
        }
        var kept = 0
        if (!isInUse(roleId)) {
            for (userId in gateway.membersWithAnyRole(setOf(roleId))) {
                if (isInUse(roleId)) break
                val result = apply(userId, roleId, "remove") { gateway.remove(userId, roleId, REASON) }
                if (result is RoleChangeResult.Denied) {
                    logger.warn("Retired role {} stays retired: the bot cannot manage it; move it below the bot's highest role or delete it", roleId)
                    return
                }
                if (result is RoleChangeResult.Failed) kept++
            }
        }
        if (kept > 0) {
            logger.warn("Retired role {} stays retired: {} member(s) still hold it, the next full pass retries", roleId, kept)
            return
        }
        database.transaction { ProductQueries.forgetRetirement(this, roleId, retiredAt) }
    }

    private suspend fun isInUse(roleId: Long): Boolean =
        roleId == customerRoleId || database.transaction {
            ProductQueries.roleIds(this).containsValue(roleId) || policies.all(this).values.any { it.subuserRoleId == roleId }
        }

    /** Reconciles one member now; the queue calls it, tests may too. */
    suspend fun reconcile(userId: Long) {
        val state = loadState(userId)
        val managed = DesiredRoles.managed(state, customerRoleId)
        val current = gateway.rolesOf(userId)
        if (current == null) {
            logger.debug("User {} is not in the guild, skipped", userId)
            return
        }
        val diff = RoleDiff.between(current, DesiredRoles.desired(userId, state, now(), customerRoleId), managed)
        if (diff.isEmpty) return
        for (roleId in diff.add) {
            if (apply(userId, roleId, "add") { gateway.add(userId, roleId, REASON) } == RoleChangeResult.NotMember) return
        }
        for (roleId in diff.remove) {
            if (apply(userId, roleId, "remove") { gateway.remove(userId, roleId, REASON) } == RoleChangeResult.NotMember) return
        }
    }

    /** Makes one change and logs its result; after [RoleChangeResult.NotMember] the member's other changes are pointless. */
    private suspend fun apply(userId: Long, roleId: Long, verb: String, change: suspend () -> RoleChangeResult): RoleChangeResult {
        limiter.acquire()
        val result = change()
        when (result) {
            RoleChangeResult.Applied -> logger.info("Role change: {} role {} for user {}", verb, roleId, userId)
            RoleChangeResult.NotMember -> logger.debug("User {} left the guild during the pass", userId)
            is RoleChangeResult.Denied -> logger.warn("Cannot {} role {} for user {}: {}. The bot's role must sit above it.", verb, roleId, userId, result.detail)
            is RoleChangeResult.Failed -> logger.warn("Could not {} role {} for user {}: {}", verb, roleId, userId, result.detail)
        }
        return result
    }

    /** With [userId] only that member's own and shared licenses, grants and the blocks that reach them are read; without it, all of them. */
    private suspend fun loadState(userId: Long? = null): RoleState = database.transaction {
        val shared = if (userId == null) grants.all() else grants.of(userId)
        val relevant = if (userId == null) {
            licenses.all(this)
        } else {
            licenses.relevantTo(this, userId, shared.map { it.licenseId })
        }
        val blocked = if (userId == null) blocks.all() else blocks.of(relevant.mapTo(HashSet()) { it.holderDiscordId } + userId)
        val policy = policies.all(this)
        RoleState(
            ProductQueries.roleIds(this),
            relevant,
            shared,
            blocked,
            ProductQueries.retiredRoles(this),
            policy.mapValues { it.value.grace },
            policy.mapNotNull { (productId, p) -> p.subuserRoleId?.let { productId to it } }.toMap(),
        )
    }

    private companion object {
        const val REASON = "License sync"
    }
}
