package gg.aquatic.bot.verify.review

import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicReference

/**
 * A [ReviewChannel] that asks [delegate] whether the channel is still fit before every post. The channel can be opened to
 * `@everyone` or lose a permission after the bot started, and can be fixed again later, so nothing is remembered but the last
 * answer, which is logged when it changes.
 */
class CheckedReviewChannel(private val delegate: ReviewChannel) : ReviewChannel {
    private val logger = LoggerFactory.getLogger(CheckedReviewChannel::class.java)
    private val lastFit = AtomicReference<Boolean?>(null)

    override suspend fun problems(): List<String> {
        val problems = delegate.problems()
        val fit = problems.isEmpty()
        val before = lastFit.getAndSet(fit)
        if (fit && before == false) logger.info("Verification is on again: the review channel is fit")
        if (!fit && before != false) logger.error("Verification stays off: {}", problems.joinToString("; "))
        return problems
    }

    override suspend fun postReview(card: ReviewCard): Long {
        ensureFit()
        return delegate.postReview(card)
    }

    override suspend fun postFlag(flag: ClaimFlag) {
        ensureFit()
        delegate.postFlag(flag)
    }

    override suspend fun postReminder(reviewId: Long) {
        ensureFit()
        delegate.postReminder(reviewId)
    }

    override suspend fun markDecided(messageId: Long, text: String) = delegate.markDecided(messageId, text)

    private suspend fun ensureFit() {
        val problems = problems()
        if (problems.isNotEmpty()) throw ReviewChannelUnavailable("The review channel is not fit: ${problems.joinToString("; ")}")
    }
}
