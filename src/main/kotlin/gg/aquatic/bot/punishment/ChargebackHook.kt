package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason

/**
 * What a marketplace chargeback leads to: a global blacklist of the holder and of the payment, written as the system
 * actor `chargeback`. A payment already blacklisted answers [PunishResult.PaymentKnown] and writes nothing, so a repeated
 * notification never doubles the punishment.
 */
class ChargebackHook(private val store: PunishmentStore) {
    suspend fun chargeback(payment: PaymentRef, holder: Long): PunishResult =
        store.create(ACTOR, REASON, PunishmentRequest(holder, PunishmentType.BLACKLIST, payment = payment), newPaymentOnly = true)

    private companion object {
        val ACTOR = Actor.System("chargeback")
        val REASON = checkNotNull(Reason.parse("chargeback reported by the marketplace"))
    }
}
