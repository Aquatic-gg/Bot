package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.marketplace.ProviderResult

/** Asks a marketplace whether one of the reviewers of a resource is among the given buyer references. */
fun interface ReviewLookup {
    /**
     * Ok(true) only when a review of [resourceId] was written by one of [buyerRefs]; Ok(false) only when every review was read
     * and none was. Anything that left the answer incomplete is a failure or a rate limit, never Ok(false).
     */
    suspend fun hasReview(resourceId: Long, buyerRefs: Set<String>): ProviderResult<Boolean>
}
