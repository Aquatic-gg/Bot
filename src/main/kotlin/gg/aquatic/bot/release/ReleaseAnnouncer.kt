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
    private val held = ConcurrentHashMap.newKeySet<String>()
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
            val claim = claims.find(queued.productId, tag) ?: return
            if (claim.status != ReleaseClaimStatus.PENDING) {
                // A row older than the one-release rule for v1.2.0 and 1.2.0: the release is settled under its other spelling,
                // so this one would come back with every retry pass and never be posted.
                if (claim.tag != tag) {
                    claims.markDropped(queued.productId, tag)
                    logger.info("Release {} of product {} is not announced, it is settled as {}", tag, queued.productId, claim.tag)
                }
                return
            }
            val product = products().firstOrNull { it.id == claim.productId }
            if (product == null || product.status != ProductStatus.ACTIVE) {
                claims.markDropped(claim.productId, claim.tag)
                held.remove(key(claim))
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
                    if (firstHold(key(claim))) {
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
            held.remove(key(claim))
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

    /**
     * True the first time this process holds the claim, whatever its age, so a restart or a retry pass logs the hold once.
     * A claim leaves the set when it is posted or dropped; a full set starts over, which costs only a repeated info line.
     */
    private fun firstHold(key: String): Boolean {
        if (held.size >= MAX_HELD && key !in held) held.clear()
        return held.add(key)
    }

    private companion object {
        const val QUEUE_SIZE = 32
        const val MAX_HELD = 1024
        val STOP_GRACE = 2.seconds
    }
}
