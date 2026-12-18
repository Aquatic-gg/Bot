package gg.aquatic.bot.release

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/**
 * Posts the claimed releases one at a time, so the channel receives them in order and a claim is never in two posts at
 * once. A claim that cannot be queued or posted stays PENDING and is picked up by [ReleaseRetryJob]. Delivery is
 * at-least-once: when the process dies between the post and the stored mark, the retry posts the release again. The text
 * comes from [changelog] at post time; a claim whose BuiltByBit update does not exist yet waits without an attempt counted.
 */
class ReleaseAnnouncer(
    private val claims: ReleaseClaims,
    private val channel: ReleaseChannel,
    private val products: suspend () -> List<Product>,
    private val recordRelease: suspend (productId: Long, tag: String, at: Instant) -> Unit,
    private val refreshShowcase: suspend (productId: Long) -> Unit,
    private val changelog: ChangelogResolver,
    private val clock: Clock,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Service {
    override val name = "release-announcer"

    private val logger = LoggerFactory.getLogger(ReleaseAnnouncer::class.java)
    private val queue = Channel<ReleaseClaim>(QUEUE_SIZE)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var worker: Job? = null

    override suspend fun start() {
        worker = scope.launch {
            for (claim in queue) {
                try {
                    announce(claim)
                } finally {
                    inFlight.remove(key(claim))
                }
            }
        }
    }

    override suspend fun stop() {
        queue.close()
        scope.coroutineContext[Job]?.cancel()
        withTimeoutOrNull(STOP_GRACE) { worker?.join() }
    }

    /** False when the claim is already queued or the queue is full; it then stays PENDING for the retry. */
    fun enqueue(claim: ReleaseClaim): Boolean {
        if (!inFlight.add(key(claim))) return false
        if (queue.trySend(claim).isSuccess) return true
        inFlight.remove(key(claim))
        logger.warn("Release announcement queue is full, {} of product {} waits for the retry", claim.tag, claim.productId)
        return false
    }

    private suspend fun announce(queued: ReleaseClaim) {
        val tag = queued.tag
        try {
            val claim = claims.find(queued.productId, tag)?.takeIf { it.status == ReleaseClaimStatus.PENDING } ?: return
            val product = products().firstOrNull { it.id == claim.productId }
            if (product == null || product.status != ProductStatus.ACTIVE) {
                claims.markDropped(claim.productId, claim.tag)
                logger.info("Release {} of product {} is not announced, the product is gone or archived", tag, claim.productId)
                return
            }
            if (!channel.available()) {
                logger.warn("Release {} of {} waits: the release channel is not reachable", tag, product.slug)
                return
            }
            val problems = channel.problems()
            if (problems.isNotEmpty()) {
                logger.warn("Release {} of {} is not posted: {}", tag, product.slug, problems.joinToString("; "))
                failed(claim.productId, claim.tag)
                return
            }
            val post = when (val decision = changelog.resolve(product, claim, clock.instant())) {
                is ChangelogDecision.Wait -> {
                    if (Duration.between(claim.claimedAt, clock.instant()) < FIRST_HOLD) {
                        logger.info("Release {} of {} waits for its BuiltByBit update: {}", tag, product.slug, decision.reason)
                    } else {
                        logger.debug("Release {} of {} still waits for its BuiltByBit update: {}", tag, product.slug, decision.reason)
                    }
                    return
                }
                is ChangelogDecision.Post -> decision
            }
            val messageId = channel.post(ReleaseAnnouncement(post.title, post.body, post.url, product.pingRoleId))
            claims.markPosted(claim.productId, claim.tag, messageId, clock.instant())
            logger.info("Release {} of {} announced", tag, product.slug)
            afterPost(claim)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unavailable: ReleaseChannelUnavailable) {
            logger.warn("Release {} of product {} waits: {}", tag, queued.productId, unavailable.message)
        } catch (failure: Exception) {
            logger.warn("Posting release {} of product {} failed: {}", tag, queued.productId, failure.javaClass.simpleName, failure)
            failed(queued.productId, tag)
        }
    }

    private suspend fun failed(productId: Long, tag: String) {
        try {
            val attempts = claims.markFailed(productId, tag)
            if (attempts != null && attempts >= ReleaseRetryJob.MAX_ATTEMPTS) {
                logger.error("Release {} of product {} failed {} times and is no longer retried; it needs a look", tag, productId, attempts)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (storeFailure: Exception) {
            logger.warn("Could not count the failed post of {} of product {}", tag, productId, storeFailure)
        }
    }

    // The post stands whatever happens here: the daily showcase pass brings the card up to date later.
    private suspend fun afterPost(claim: ReleaseClaim) {
        try {
            recordRelease(claim.productId, claim.tag, claim.publishedAt)
            refreshShowcase(claim.productId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("Showcase refresh after release {} of product {} failed", claim.tag, claim.productId, failure)
        }
    }

    private fun key(claim: ReleaseClaim) = "${claim.productId}:${ReleaseTag.bare(claim.tag)}"

    private companion object {
        const val QUEUE_SIZE = 32
        val STOP_GRACE = 2.seconds

        /** The retry pass only takes claims older than this, so a hold seen within it is the first one. */
        val FIRST_HOLD: Duration = Duration.ofMinutes(1)
    }
}
