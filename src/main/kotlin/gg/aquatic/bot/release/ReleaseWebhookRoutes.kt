package gg.aquatic.bot.release

import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * GitHub's `release` webhook. The order is the defence: the per-client limit, the size cap, then the signature over the
 * raw bytes, and only a signed body is ever parsed. A published, final release of a registered repository is claimed
 * once per (product, tag) before it is queued, so a redelivery or a replayed request answers 200 and posts nothing.
 */
class ReleaseWebhookRoutes(
    private val secret: String,
    private val products: suspend () -> List<Product>,
    private val claims: ReleaseClaims,
    private val enqueue: (ReleaseClaim) -> Boolean,
    private val guard: ApiRateGuard,
    private val clock: Clock,
) : HttpRoutes {
    private val logger = LoggerFactory.getLogger(ReleaseWebhookRoutes::class.java)

    override fun Route.install() {
        post(PATH) { receive(call) }
    }

    private suspend fun receive(call: ApplicationCall) {
        if (!guard.admitClient(call)) return
        val bytes = readBody(call) ?: return
        if (!GitHubSignature.verify(secret, bytes, call.request.headers[GitHubSignature.HEADER])) {
            logger.warn("A release webhook with a missing or wrong signature was refused")
            ApiError.UNAUTHENTICATED.respond(call)
            return
        }
        if (call.request.headers[EVENT_HEADER] != "release") {
            call.respond(HttpStatusCode.NoContent)
            return
        }
        val delivery = call.request.headers[DELIVERY_HEADER]?.takeIf { DELIVERY_ID.matches(it) }
        try {
            val event = ReleaseEventParser.parse(bytes)
            if (event == null) {
                logger.warn("A signed release webhook {} had an unreadable payload", delivery)
                ApiError.BAD_REQUEST.respond(call)
                return
            }
            call.respond(handle(event, delivery))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("Handling release webhook {} failed", delivery, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    private suspend fun handle(event: ReleaseEvent, delivery: String?): HttpStatusCode {
        if (event.action !in ANNOUNCED_ACTIONS || event.draft || event.prerelease) return HttpStatusCode.NoContent
        val product = products().firstOrNull { it.status == ProductStatus.ACTIVE && it.githubRepo == event.repository }
        if (product == null) {
            logger.info("Release webhook {} for {} matches no active product", delivery, event.repository)
            return HttpStatusCode.NoContent
        }
        val now = clock.instant()
        val claim = ReleaseClaim(
            productId = product.id,
            tag = event.tag,
            deliveryId = delivery,
            title = ReleaseText.title(product.name, event.name, event.tag),
            body = ReleaseText.changelog(event.body),
            url = event.url,
            publishedAt = event.publishedAt ?: now,
            claimedAt = now,
        )
        if (!claims.claim(claim)) {
            logger.info("Release {} of {} was announced before, delivery {} ignored", event.tag, product.slug, delivery)
            return HttpStatusCode.OK
        }
        logger.info("Release {} of {} claimed by delivery {}", event.tag, product.slug, delivery)
        enqueue(claim)
        return HttpStatusCode.Accepted
    }

    private suspend fun readBody(call: ApplicationCall): ByteArray? {
        val declared = call.request.contentLength()
        if (declared != null && declared > MAX_BYTES) {
            ApiError.PAYLOAD_TOO_LARGE.respond(call)
            return null
        }
        val bytes = call.receiveChannel().readRemaining(MAX_BYTES + 1L).readByteArray()
        if (bytes.size > MAX_BYTES) {
            ApiError.PAYLOAD_TOO_LARGE.respond(call)
            return null
        }
        return bytes
    }

    companion object {
        const val PATH = "/hooks/github"
        const val MAX_BYTES = 256 * 1024

        private const val EVENT_HEADER = "X-GitHub-Event"
        private const val DELIVERY_HEADER = "X-GitHub-Delivery"
        private val ANNOUNCED_ACTIONS = setOf("published", "released")
        private val DELIVERY_ID = Regex("[0-9A-Za-z-]{1,64}")
    }
}
