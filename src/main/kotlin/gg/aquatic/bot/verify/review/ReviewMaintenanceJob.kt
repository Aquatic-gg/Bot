package gg.aquatic.bot.verify.review

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.config.VerifyConfig
import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.discord.DirectMessages
import gg.aquatic.bot.schedule.ScheduledJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ReviewMaintenanceJob(
    config: VerifyConfig,
    private val audited: AuditedTransactions,
    private val store: ReviewStore,
    private val channel: CheckedReviewChannel,
    private val dms: DirectMessages,
    private val clock: Clock,
) : ScheduledJob {
    override val name = "verification-reviews"
    override val initialDelay = 1.minutes
    override val interval = 5.minutes

    private val logger = LoggerFactory.getLogger(ReviewMaintenanceJob::class.java)
    private val reminderAge = Duration.ofDays(config.reminderDays.toLong())
    private val expiryAge = Duration.ofDays(config.expiryDays.toLong())

    override suspend fun run() {
        for (i in 1..BATCH_SIZE) {
            val review = claim(expire = true) ?: break
            notifyExpiry(review)
        }
        val problems = withTimeoutOrNull(CHANNEL_TIMEOUT) { channel.problems() } ?: return
        if (problems.isNotEmpty()) return
        for (i in 1..BATCH_SIZE) {
            val review = claim(expire = false) ?: break
            try {
                if (withTimeoutOrNull(CHANNEL_TIMEOUT) { channel.postReminder(review.id) } == null) {
                    logger.warn("Reminder for review {} timed out, delivery is uncertain", review.id)
                }
            } catch (failure: ReviewChannelUnavailable) {
                // A definite refusal is safe to retry, unlike a timeout after submitting the message.
                audited.write(ACTOR, REASON) { scope ->
                    store.markReminder(scope, review.id, null)
                    scope.noChange()
                }
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.warn("Delivery of the reminder for review {} is uncertain, not sending it twice", review.id, failure)
            }
        }
    }

    private suspend fun claim(expire: Boolean): VerificationReview? = audited.write(ACTOR, REASON) { scope ->
        val now = clock.instant()
        val cutoff = now.minus(expiryAge)
        val review = if (expire) store.lockDue(scope, cutoff) else store.lockDue(scope, now.minus(reminderAge), cutoff)
        if (review == null) {
            scope.noChange()
            return@write null
        }
        if (expire) {
            store.decide(scope, review.id, ReviewStatus.EXPIRED, null, null, now)
        } else {
            store.markReminder(scope, review.id, now)
        }
        scope.record(
            if (expire) EXPIRE else REMINDER,
            AuditTarget(AuditTargetKind.USER, scope.subject(review.userId)),
            after = Snapshot(mapOf("review" to review.id.toString())),
            affected = review.userId,
        )
        review
    }

    private suspend fun notifyExpiry(review: VerificationReview) {
        review.messageId?.let { messageId ->
            try {
                val closed = withTimeoutOrNull(CHANNEL_TIMEOUT) {
                    channel.markDecided(messageId, ReviewText.expired(review.id))
                }
                if (closed == null) logger.warn("Closing the staff card for expired review {} timed out", review.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logger.warn("Could not close the staff card for expired review {}", review.id, failure)
            }
        }
        when (val result = dms.send(review.userId, ReviewText.dmExpired(review.id))) {
            DirectMessageResult.Sent -> Unit
            DirectMessageResult.Closed -> logger.info("Direct messages are closed for expired review {}", review.id)
            is DirectMessageResult.Failed -> logger.warn("Expiry notice failed for review {} (timeout: {})", review.id, result.timedOut)
        }
    }

    private companion object {
        const val BATCH_SIZE = 25
        val CHANNEL_TIMEOUT = 10.seconds
        val ACTOR = Actor.System("verify")
        val REASON = checkNotNull(Reason.parse("pending verification review maintenance"))
        val EXPIRE = AuditAction("verify.review_expire")
        val REMINDER = AuditAction("verify.review_reminder_attempt")
    }
}
