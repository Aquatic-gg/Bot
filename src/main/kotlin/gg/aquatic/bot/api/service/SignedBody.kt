package gg.aquatic.bot.api.service

import gg.aquatic.bot.api.ApiError
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray

/** Reads the body of a signed call, never more than the limit of the route, before anything about the call is trusted. */
internal object SignedBody {
    const val MAX_BYTES = 16 * 1024

    /** The body bytes, or null after a body over [maxBytes] has been answered with `payload_too_large`. */
    suspend fun read(call: ApplicationCall, maxBytes: Int = MAX_BYTES): ByteArray? {
        val declared = call.request.contentLength()
        if (declared != null && declared > maxBytes) {
            ApiError.PAYLOAD_TOO_LARGE.respond(call)
            return null
        }
        val bytes = call.receiveChannel().readRemaining(maxBytes + 1L).readByteArray()
        if (bytes.size > maxBytes) {
            ApiError.PAYLOAD_TOO_LARGE.respond(call)
            return null
        }
        return bytes
    }
}
