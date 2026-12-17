package gg.aquatic.bot.marketplace.link

import gg.aquatic.bot.license.License
import gg.aquatic.bot.punishment.VerificationVerdict

/** What linking a marketplace purchase to a member came to. */
sealed interface LinkResult {
    /** The purchase now gives the member [license]. */
    data class Linked(val license: License) : LinkResult

    /** The same member linked this purchase before; nothing changed. */
    data class AlreadyLinked(val license: License) : LinkResult

    /** Another member holds this purchase. The answer names no license, so it leaks nothing about them. */
    data object AlreadyClaimed : LinkResult

    /** Staff already handled this payment for the same member, possibly with a time limit. */
    data object ManuallyClaimed : LinkResult

    data object ListingChanged : LinkResult

    /** A temporary purchase whose end is already past. */
    data object Expired : LinkResult

    /** The marketplace does not report the purchase as standing. */
    data object NotActive : LinkResult

    /** The member or the payment is blacklisted. */
    data class Blacklisted(val verdict: VerificationVerdict) : LinkResult
}
