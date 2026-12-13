package gg.aquatic.bot.punishment

import java.time.Instant

/** [productId] is null for a punishment that covers every product. */
data class Punishment(
    val id: Long,
    val userId: Long,
    val type: PunishmentType,
    val productId: Long?,
    val createdAt: Instant,
    val expiresAt: Instant?,
    val endedAt: Instant?,
    val endKind: PunishmentEndKind?,
) {
    fun activeAt(now: Instant): Boolean = endedAt == null && (expiresAt == null || expiresAt.isAfter(now))
}
