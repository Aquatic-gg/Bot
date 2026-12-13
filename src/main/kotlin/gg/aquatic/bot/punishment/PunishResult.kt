package gg.aquatic.bot.punishment

sealed interface PunishResult {
    /** [subusers] is how many subusers lost (on create) or regain (on pardon) access through the holder. */
    data class Created(val punishment: Punishment, val subusers: Int) : PunishResult

    data class Pardoned(val punishment: Punishment, val subusers: Int) : PunishResult

    /** The same type is already active on the user for the same scope. */
    data class AlreadyActive(val punishmentId: Long) : PunishResult

    /** The same blacklist was already active; the payment was stored under it. */
    data class PaymentAdded(val punishmentId: Long) : PunishResult

    /** The payment is already blacklisted; nothing was written. */
    data object PaymentKnown : PunishResult

    data object UnknownProduct : PunishResult

    data object NotFound : PunishResult

    /** The punishment has already ended or its expiry has passed. */
    data object NotActive : PunishResult

    /** Staff tried to pardon their own punishment; nothing was written. */
    data object SelfPardon : PunishResult
}
