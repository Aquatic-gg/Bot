package gg.aquatic.bot.reviewfeed.store

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Marketplace

/** What the feed remembers between passes. Every write that moves a state names the state it expects, so two writers cannot both win. */
interface ReviewFeedStore {
    suspend fun entriesOf(marketplace: Marketplace, listing: ListingRef): List<FeedEntry>

    suspend fun isSeeded(marketplace: Marketplace, listing: ListingRef): Boolean

    /** Records [reviewRefs] as already there and the listing as seeded, in one transaction; existing rows stay as they are. */
    suspend fun seed(marketplace: Marketplace, listing: ListingRef, reviewRefs: Collection<String>)

    /**
     * Takes the right to post [reviewRef]: true for a review the feed did not know and for a REMOVED one the marketplace lists
     * again, false when the row is held in any other state.
     */
    suspend fun claim(marketplace: Marketplace, listing: ListingRef, reviewRef: String): Boolean

    /** Reopen only this failure, never a newer failure or a row another pass already reopened. */
    suspend fun retryFailed(entry: FeedEntry): Boolean

    /** PENDING to POSTED with the message, also when the message was found in the channel after a crash; false when the row was not PENDING. */
    suspend fun markPosted(marketplace: Marketplace, reviewRef: String, channelId: Long, messageId: Long, contentHash: String): Boolean

    /** Stores the hash of the card the message now shows; only for a POSTED row. */
    suspend fun markEdited(marketplace: Marketplace, reviewRef: String, contentHash: String)

    /** Moves the row to [to] only while it is in one of [from]; false when it was not. */
    suspend fun setState(marketplace: Marketplace, reviewRef: String, from: Set<FeedState>, to: FeedState): Boolean

    /** The row's misses after one more answer that did not list it. */
    suspend fun recordMiss(marketplace: Marketplace, reviewRef: String): Int

    suspend fun clearMisses(marketplace: Marketplace, reviewRef: String)

    /** The row's attempts after one more failed post of a PENDING row. */
    suspend fun recordFailure(marketplace: Marketplace, reviewRef: String): Int
}
