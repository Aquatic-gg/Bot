package gg.aquatic.bot.reviewfeed

import gg.aquatic.bot.reconcile.RoleChangeLimiter
import gg.aquatic.bot.reviewfeed.channel.FeedEdit
import gg.aquatic.bot.reviewfeed.channel.FeedMessage
import gg.aquatic.bot.reviewfeed.channel.ReviewFeedChannel
import gg.aquatic.bot.reviewfeed.store.FeedState
import gg.aquatic.bot.reviewfeed.store.ReviewFeedStore
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

/**
 * Performs the planned writes of one pass: posts oldest first, then edits, then deletes, at most [maxWrites] Discord calls,
 * each paced by [limiter]. A write that does not fit waits for the next pass, which plans it again. A post that may already
 * exist, because an earlier pass claimed it, is first looked for among the channel's recent messages by its footer.
 */
class FeedWriter(
    private val store: ReviewFeedStore,
    private val channel: ReviewFeedChannel,
    private val limiter: RoleChangeLimiter = RoleChangeLimiter(WRITES_PER_WINDOW, WINDOW_MILLIS),
    private val maxWrites: Int = MAX_WRITES,
) {
    private val logger = LoggerFactory.getLogger(FeedWriter::class.java)

    suspend fun apply(writes: List<FeedWrite>) {
        var budget = maxWrites
        var recent: List<FeedMessage>? = null
        var recentFailed = false
        suspend fun recentMessages(write: FeedWrite): List<FeedMessage>? {
            if (recent == null && !recentFailed) {
                recent = guarded("read recent messages", write) { channel.recent(RECOVERY_WINDOW) }
                recentFailed = recent == null
            }
            return recent
        }
        for (post in writes.filterIsInstance<FeedWrite.Post>().sortedBy { it.createdAt }) {
            if (post.recovering) {
                val messages = recentMessages(post) ?: continue
                val adopted = messages.firstOrNull { it.footer == post.card.footer }
                if (adopted != null) {
                    guarded("adopt message", post) {
                        store.markPosted(post.marketplace, post.reviewRef, channel.channelId, adopted.id, ADOPTED_HASH)
                    }
                    continue
                }
            }
            if (budget-- <= 0) return
            guarded("post", post) { post(post) }
        }
        for (edit in writes.filterIsInstance<FeedWrite.Edit>()) {
            if (budget-- <= 0) return
            guarded("edit", edit) { edit(edit) }
        }
        for (delete in writes.filterIsInstance<FeedWrite.Delete>()) {
            var messageId = delete.messageId
            if (messageId == null) {
                val messages = recentMessages(delete) ?: continue
                messageId = messages.firstOrNull { it.footer == delete.footer }?.id
            }
            if (messageId == null) {
                guarded("remove row", delete) { store.setState(delete.marketplace, delete.reviewRef, setOf(delete.from), FeedState.REMOVED) }
                continue
            }
            if (budget-- <= 0) return
            guarded("delete", delete) { delete(delete, messageId) }
        }
    }

    private suspend fun post(post: FeedWrite.Post) {
        limiter.acquire()
        val messageId = try {
            channel.send(post.card)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val attempts = store.recordFailure(post.marketplace, post.reviewRef)
            if (attempts >= MAX_ATTEMPTS) {
                store.setState(post.marketplace, post.reviewRef, setOf(FeedState.PENDING), FeedState.FAILED)
                logger.error("Review {} {} failed to post {} times, retrying after 24 hours if still listed", post.marketplace, post.reviewRef, attempts, e)
            } else {
                logger.warn("Review {} {} could not be posted (attempt {})", post.marketplace, post.reviewRef, attempts, e)
            }
            return
        }
        if (!store.markPosted(post.marketplace, post.reviewRef, channel.channelId, messageId, post.card.hash)) {
            logger.warn("Review {} {} was posted as message {} but its row was no longer pending", post.marketplace, post.reviewRef, messageId)
        }
    }

    private suspend fun edit(edit: FeedWrite.Edit) {
        limiter.acquire()
        when (channel.edit(edit.messageId, edit.card)) {
            FeedEdit.Edited -> store.markEdited(edit.marketplace, edit.reviewRef, edit.card.hash)
            FeedEdit.Missing -> {
                store.setState(edit.marketplace, edit.reviewRef, setOf(FeedState.POSTED), FeedState.HIDDEN)
                logger.info("Review {} {} was deleted from the channel by staff and stays hidden", edit.marketplace, edit.reviewRef)
            }
        }
    }

    private suspend fun delete(delete: FeedWrite.Delete, messageId: Long) {
        limiter.acquire()
        if (channel.delete(messageId)) {
            store.setState(delete.marketplace, delete.reviewRef, setOf(delete.from), FeedState.REMOVED)
        } else {
            store.setState(delete.marketplace, delete.reviewRef, setOf(delete.from), FeedState.HIDDEN)
            logger.info("Review {} {} was already deleted from the channel by staff and stays hidden", delete.marketplace, delete.reviewRef)
        }
    }

    private suspend fun <T> guarded(what: String, write: FeedWrite, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn("Review feed could not {} for {} {}", what, write.marketplace, write.reviewRef, e)
        null
    }

    companion object {
        const val MAX_WRITES = 30
        const val WRITES_PER_WINDOW = 4
        const val WINDOW_MILLIS = 5_000L
        const val RECOVERY_WINDOW = 100
        const val MAX_ATTEMPTS = 5

        /** Stored for an adopted message, whose shown card is unknown: it never equals a real hash, so the next pass edits it to the current card. */
        val ADOPTED_HASH = "0".repeat(64)
    }
}
