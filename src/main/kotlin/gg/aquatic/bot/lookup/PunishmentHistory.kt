package gg.aquatic.bot.lookup

import gg.aquatic.bot.punishment.PunishmentEndKind
import gg.aquatic.bot.punishment.PunishmentType
import java.time.Instant

/**
 * The newest punishments of one member, ended ones included, newest first, and how many older ones exist beyond them. It
 * holds no payment reference: payments are never read for it.
 */
data class PunishmentHistory(val userId: Long, val entries: List<Past>, val older: Long) {
    /** [product] is null for a punishment that covers every product; [endedAt] and [endKind] are null while it has not ended. */
    data class Past(
        val id: Long,
        val type: PunishmentType,
        val product: UserProfile.ProductRef?,
        val createdAt: Instant,
        val expiresAt: Instant?,
        val endedAt: Instant?,
        val endKind: PunishmentEndKind?,
    )
}
