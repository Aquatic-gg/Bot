package gg.aquatic.bot.punishment

import java.time.Duration

/** What a punishment is made of; [duration] null means until pardoned, [payment] is only kept for a blacklist. */
data class PunishmentRequest(
    val userId: Long,
    val type: PunishmentType,
    val productId: Long? = null,
    val duration: Duration? = null,
    val payment: PaymentRef? = null,
)
