package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.product.Marketplace
import java.security.MessageDigest

/**
 * What one review message shows, independent of Discord. [footer] carries the public review id, which is how a message
 * is found again after a crash; [hash] covers every shown part, so an unchanged card is never edited.
 */
data class ReviewFeedCard(
    val title: String,
    val description: String,
    val verifiedBuyer: Boolean,
    val footer: String,
    val linkUrl: String?,
) {
    /** SHA-256 in hex over every part, each prefixed with its length so no two different cards share an encoding. */
    val hash: String by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        fun part(text: String) = digest.update("${text.length}:$text".toByteArray(Charsets.UTF_8))
        part(title)
        part(description)
        part(verifiedBuyer.toString())
        part(footer)
        part(linkUrl.orEmpty())
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** The footer prefix that tells a review message from any other message of the bot. */
        const val MARKER = "Aquatic reviews"

        fun footer(marketplace: Marketplace, reviewRef: String): String = "$MARKER · ${marketplace.displayName} #$reviewRef"
    }
}
