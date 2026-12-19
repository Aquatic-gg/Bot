package gg.aquatic.bot.pings

import gg.aquatic.bot.command.MemberCooldown
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reconcile.GuildRoleGateway
import gg.aquatic.bot.reconcile.RoleChangeLimiter
import gg.aquatic.bot.reconcile.RoleChangeResult
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * Lets members opt in and out of the ping role of a product. The roles on offer are read from the registry on every call: only
 * a role that is the ping role of an active product, and that the submitted menu offered, is ever added or removed. Everything
 * else the member holds, and every value the client sends that is not on offer, is left alone.
 */
class PingRoles(
    private val products: suspend () -> List<Product>,
    private val gateway: GuildRoleGateway,
    private val limiter: RoleChangeLimiter,
    private val cooldown: MemberCooldown = MemberCooldown(CHANGE_WINDOW_MILLIS),
) {
    private val logger = LoggerFactory.getLogger(PingRoles::class.java)

    suspend fun menu(userId: Long): PingMenuState {
        val choices = choices()
        if (choices.isEmpty()) return PingMenuState.NoPings
        return when (val member = member(userId)) {
            Member.Absent -> PingMenuState.NotMember
            Member.Unreadable -> PingMenuState.Unavailable
            is Member.Holds -> PingMenuState.Open(choices, choices.map { it.roleId }.filter { it in member.roleIds }.toSet())
        }
    }

    /** [offered] are the option values of the menu that was submitted and [selected] the values the member left ticked. */
    suspend fun apply(userId: Long, offered: Collection<String>, selected: Collection<String>): PingOutcome {
        val choices = choices()
        if (choices.isEmpty()) return PingOutcome.NoPings
        val byValue = choices.associateBy { it.value }
        val touched = offered.filter { it in byValue }.toSet()
        val wanted = selected.filter { it in touched }.toSet()
        val ignored = selected.any { it !in touched }

        val held = when (val member = member(userId)) {
            Member.Absent -> return PingOutcome.NotMember
            Member.Unreadable -> return PingOutcome.Unavailable
            is Member.Holds -> member.roleIds
        }
        val candidates = touched.filter { it in wanted }.map { byValue.getValue(it) }.filter { it.roleId !in held }
        val dangerous = if (candidates.isEmpty()) emptySet() else gateway.dangerousRoles(candidates.mapTo(mutableSetOf()) { it.roleId })
        val toAdd = candidates.filter { it.roleId !in dangerous }
        val withheld = candidates.filter { it.roleId in dangerous }.map { it.name }
        val toRemove = touched.filter { it !in wanted }.map { byValue.getValue(it) }.filter { it.roleId in held }
        if (toAdd.isEmpty() && toRemove.isEmpty()) {
            return if (withheld.isEmpty()) PingOutcome.Unchanged(ignored) else PingOutcome.Changed(emptyList(), emptyList(), emptyList(), ignored, withheld)
        }

        val wait = cooldown.admit(userId)
        if (wait > 0) return PingOutcome.Cooldown((wait + 999) / 1000)

        val added = mutableListOf<String>()
        val removed = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for ((choice, adding) in toAdd.map { it to true } + toRemove.map { it to false }) {
            when (val result = change(userId, choice, adding)) {
                RoleChangeResult.Applied -> (if (adding) added else removed) += choice.name
                RoleChangeResult.NotMember -> return PingOutcome.NotMember
                else -> {
                    logger.warn("Discord did not change ping role {} of user {}: {}", choice.roleId, userId, result)
                    failed += choice.name
                }
            }
        }
        return PingOutcome.Changed(added, removed, failed, ignored, withheld)
    }

    private suspend fun change(userId: Long, choice: PingChoice, add: Boolean): RoleChangeResult {
        limiter.acquire()
        return try {
            if (add) gateway.add(userId, choice.roleId, REASON) else gateway.remove(userId, choice.roleId, REASON)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("Changing ping role {} of user {} failed", choice.roleId, userId, failure)
            RoleChangeResult.Failed("the request failed")
        }
    }

    private suspend fun choices(): List<PingChoice> =
        products()
            .filter { it.status == ProductStatus.ACTIVE }
            .mapNotNull { product -> product.pingRoleId?.let { PingChoice(it, product.name) } }
            .distinctBy { it.roleId }
            .sortedBy { it.name.lowercase() }
            .take(MAX_CHOICES)

    private suspend fun member(userId: Long): Member = try {
        gateway.rolesOf(userId)?.let { Member.Holds(it) } ?: Member.Absent
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logger.warn("Reading the roles of user {} failed", userId, failure)
        Member.Unreadable
    }

    private sealed interface Member {
        data class Holds(val roleIds: Set<Long>) : Member

        data object Absent : Member

        data object Unreadable : Member
    }

    companion object {
        /** Discord's limit of options in one select menu. */
        const val MAX_CHOICES = 25
        private const val CHANGE_WINDOW_MILLIS = 10_000L
        private const val REASON = "Release ping opt-in"
    }
}
