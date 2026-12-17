package gg.aquatic.bot.marketplace

import java.time.Instant

/** What a provider found for one purchase in a complete answer. */
sealed interface PurchaseState {
    /** The purchase stands; [expiresAt] is null for a permanent license. */
    data class Active(val expiresAt: Instant?) : PurchaseState

    /** The marketplace says the purchase ended, for [kind]; no second sighting is needed. */
    data class Ended(val kind: EndedKind) : PurchaseState

    /** A complete answer did not list the purchase. For a marketplace without a refund signal this is the only one, so the poller confirms it before it acts. */
    data object Absent : PurchaseState

    /** The provider could not prove it sees this purchase's listing (BuiltByBit: the token is not shown to see the resource); it counts no miss (a purchase already past its end still expires). */
    data object Unknown : PurchaseState
}
