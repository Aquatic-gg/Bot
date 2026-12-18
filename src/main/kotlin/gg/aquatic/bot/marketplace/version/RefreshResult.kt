package gg.aquatic.bot.marketplace.version

/** How a staff refresh of one listing came out. */
sealed interface RefreshResult {
    data object UnknownProduct : RefreshResult

    data object NoListing : RefreshResult

    /** No reader for the marketplace: its key is not configured. */
    data object Unavailable : RefreshResult

    /** The read happened but the store rejected the write, so nothing can be said about the stored state. */
    data object StoreFailed : RefreshResult

    /** [version] is the stored row after the read, null when nothing is stored yet. */
    data class Done(val outcome: Outcome, val version: MarketplaceVersion?) : RefreshResult {
        enum class Outcome { UPDATED, UNCHANGED, FAILED, RATE_LIMITED }
    }
}
