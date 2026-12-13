package gg.aquatic.bot.punishment

import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.discord.DirectMessages
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseTable
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.subuser.SubuserGrantTable
import gg.aquatic.bot.subuser.SubuserStatus
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.slf4j.LoggerFactory

/**
 * Who a punishment of access reaches besides the user: the subusers of the user's licenses. The roles themselves follow
 * from the block and the grants, so this only finds the people to reconcile and tell, after the change has committed.
 */
class PunishmentCascade(
    private val trigger: ReconcileTrigger,
    private val dms: DirectMessages,
    private val inactive: LicenseInactiveListener,
) {
    private val logger = LoggerFactory.getLogger(PunishmentCascade::class.java)

    /** The active subusers of [userId]'s licenses, of [productId] only when it is given. */
    internal fun subusersOf(tx: JdbcTransaction, userId: Long, productId: Long?): List<Long> = tx.run {
        val ofHolder = (LicenseTable.holderDiscordId eq userId) and (SubuserGrantTable.status eq SubuserStatus.ACTIVE.name)
        val condition = if (productId == null) ofHolder else ofHolder and (LicenseTable.productId eq productId)
        (SubuserGrantTable innerJoin LicenseTable).selectAll().where { condition }
            .map { it[SubuserGrantTable.subuserDiscordId] }
            .distinct()
    }

    /** Asks for the roles of [userId] and of [subusers] to be reconciled. */
    suspend fun reconcile(userId: Long, subusers: List<Long>) {
        trigger.enqueue(userId)
        subusers.forEach { trigger.enqueue(it) }
    }

    /** Tells the listener of each license in [stopped]; a failing listener is logged and never stops the rest. */
    suspend fun inactive(stopped: List<License>) {
        stopped.forEach { license ->
            try {
                inactive.inactive(license.id, license.holderDiscordId, license.productId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                logger.error("The inactive-license listener failed for license {}", license.id, failure)
            }
        }
    }

    /** Tells each of [subusers] [text]; an undeliverable message is logged and never stops the rest. */
    suspend fun tell(subusers: List<Long>, text: String) {
        subusers.forEach { user ->
            when (val result = dms.send(user, text)) {
                DirectMessageResult.Sent -> Unit
                DirectMessageResult.Closed -> logger.debug("A punishment notice was not delivered: the member's DMs are closed")
                is DirectMessageResult.Failed -> logger.warn("A punishment notice was not delivered: {}", result.reason)
            }
        }
    }
}
