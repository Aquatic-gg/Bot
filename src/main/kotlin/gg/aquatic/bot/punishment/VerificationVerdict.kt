package gg.aquatic.bot.punishment

sealed interface VerificationVerdict {
    data object Allowed : VerificationVerdict

    /** The member is blacklisted, whatever payment they present. */
    data object BlacklistedUser : VerificationVerdict

    /** The payment is blacklisted, whoever presents it. */
    data object BlacklistedPayment : VerificationVerdict
}
