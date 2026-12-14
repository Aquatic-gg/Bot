package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.text.LineCut
import gg.aquatic.bot.text.UntrustedText

/**
 * Turns a review into the card shown in the channel. The author is never named and the badge is a plain yes or no, so
 * the card cannot reveal who bought what; the text is cleaned and cut to Discord's limits.
 */
class ReviewFeedRenderer {
    fun render(review: MarketplaceReview, marketplace: Marketplace, productName: String, listingUrl: String?, verified: Boolean): ReviewFeedCard {
        val stars = review.stars.coerceIn(1, MAX_STARS)
        val title = "${"★".repeat(stars)}${"☆".repeat(MAX_STARS - stars)} ${productName.filter { !Character.isISOControl(it) }}"
        return ReviewFeedCard(
            title = LineCut.cut(title, MAX_TITLE),
            description = UntrustedText.clean(review.text, MAX_TEXT).ifEmpty { NO_TEXT },
            verifiedBuyer = verified,
            footer = ReviewFeedCard.footer(marketplace, review.reviewRef),
            linkUrl = listingUrl?.takeIf { it.startsWith("https://") && it.length <= MAX_URL },
        )
    }

    companion object {
        const val NO_TEXT = "No text."
        const val MAX_TITLE = 256
        const val MAX_TEXT = 3500
        const val MAX_STARS = 5
        const val MAX_URL = 512
    }
}
