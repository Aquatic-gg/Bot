package gg.aquatic.bot.lookup

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.punishment.PunishmentType
import java.time.Instant

/** An active punishment in the staff list; [memberId] is null once the member was erased, [reason] and [issuer] once their creation entry is gone. */
data class ActivePunishmentRow(
    val id: Long,
    val type: PunishmentType,
    val memberId: Long?,
    val product: UserProfile.ProductRef?,
    val reason: String?,
    val issuer: Actor?,
    val createdAt: Instant,
    val expiresAt: Instant?,
)
