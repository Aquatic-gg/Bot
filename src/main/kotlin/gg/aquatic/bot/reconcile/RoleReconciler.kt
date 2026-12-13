package gg.aquatic.bot.reconcile

import gg.aquatic.bot.app.Service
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * Brings members' product and customer roles in line with the licenses. Roles are a projection of the database, so
 * nothing here is audited. State is read in one transaction; Discord is called only after it has closed. A member
 * who fails is logged and skipped, and when the state cannot be read nothing is changed at all.
 *
 * As a [ReconcileTrigger] it queues one member; [fullPass] queues everyone who holds a license or a managed role.
 */
class RoleReconciler(
    private val database: Database,
    private val licenses: LicenseStore,
    private val gateway: GuildRoleGateway,
    private val customerRoleId: Long?,
    private val grants: SubuserGrants = SubuserGrants.None,
    private val blocks: AccessBlocks = AccessBlocks.None,
    private val limiter: RoleChangeLimiter = RoleChangeLimiter(),
    private val now: () -> Instant = Instant::now,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : Service, ReconcileTrigger, ProductRoleListener {
    override val name: String = "role-reconciler"

    private val logger = LoggerFactory.getLogger(RoleReconciler::class.java)
    private val queue = ReconcileQueue(scope) { reconcile(it) }
    private val roleChanges = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    override suspend fun start() {
        if (customerRoleId == null) logger.info("CUSTOMER_ROLE_ID is not set: license holders get their product role only")
        queue.start()
    }

    override suspend fun stop() {
        roleChanges.cancel()
        queue.stop()
    }

    override suspend fun enqueue(userId: Long) {
        queue.enqueue(userId)
    }

    /** Queues every license holder, every user a license is shared with and every member holding a managed role. */
    suspend fun fullPass() {
        val state = loadState()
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
     * The old role is no longer managed, so no pass would ever take it back: remove it from everyone who holds it
     * (unless another product has taken it over), then queue the product's license holders for the new role.
     * Runs in the background so the command that changed the role is not held up by Discord's pacing.
     */
    override suspend fun roleChanged(productId: Long, oldRoleId: Long?) {
        roleChanges.launch {
            try {
                moveRole(productId, oldRoleId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.error("Could not move the role of product {} off role {}, the next full pass queues its license holders", productId, oldRoleId, failure)
            }
        }
    }

    private suspend fun moveRole(productId: Long, oldRoleId: Long?) {
        val state = loadState()
        if (oldRoleId != null && oldRoleId !in DesiredRoles.managed(state, customerRoleId)) {
            for (userId in gateway.membersWithAnyRole(setOf(oldRoleId))) {
                apply(userId, oldRoleId, "remove") { gateway.remove(userId, oldRoleId, REASON) }
            }
        }
        state.usersOf(productId).forEach { queue.enqueue(it) }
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
            if (!apply(userId, roleId, "add") { gateway.add(userId, roleId, REASON) }) return
        }
        for (roleId in diff.remove) {
            if (!apply(userId, roleId, "remove") { gateway.remove(userId, roleId, REASON) }) return
        }
    }

    /** False when the member is gone and the remaining changes are pointless. */
    private suspend fun apply(userId: Long, roleId: Long, verb: String, change: suspend () -> RoleChangeResult): Boolean {
        limiter.acquire()
        when (val result = change()) {
            RoleChangeResult.Applied -> logger.info("Role change: {} role {} for user {}", verb, roleId, userId)
            RoleChangeResult.NotMember -> {
                logger.debug("User {} left the guild during the pass", userId)
                return false
            }
            is RoleChangeResult.Denied -> logger.warn("Cannot {} role {} for user {}: {}. The bot's role must sit above it.", verb, roleId, userId, result.detail)
            is RoleChangeResult.Failed -> logger.warn("Could not {} role {} for user {}: {}", verb, roleId, userId, result.detail)
        }
        return true
    }

    /** With [userId] only that member's own and shared licenses are read; without it, all of them. */
    private suspend fun loadState(userId: Long? = null): RoleState = database.transaction {
        val shared = grants.all()
        val relevant = if (userId == null) {
            licenses.all(this)
        } else {
            licenses.relevantTo(this, userId, shared.filter { it.userId == userId }.map { it.licenseId })
        }
        RoleState(ProductQueries.roleIds(this), relevant, shared, blocks.all())
    }

    private companion object {
        const val REASON = "License sync"
    }
}
