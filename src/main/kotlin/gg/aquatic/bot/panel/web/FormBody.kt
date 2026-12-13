package gg.aquatic.bot.panel.web

import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.readRemaining
import java.net.URLDecoder
import kotlinx.io.readByteArray

/** A bounded reader for `application/x-www-form-urlencoded` bodies; the panel never reads a form any other way. */
object FormBody {
    const val MAX_BYTES = 8 * 1024
    private const val FORM_TYPE = "application/x-www-form-urlencoded"

    enum class Refusal(val status: Int) {
        TOO_LARGE(413),
        NOT_A_FORM(415),
        MALFORMED(400),
    }

    sealed interface Parsed {
        /** Only the declared names, each exactly once, values percent-decoded. */
        data class Fields(val values: Map<String, String>) : Parsed

        data class Refused(val refusal: Refusal) : Parsed
    }

    /** Reads the request body of [call]; a missing, oversized, repeated or foreign-typed body is [Parsed.Refused]. */
    suspend fun read(call: ApplicationCall, names: Set<String>): Parsed {
        refusal(call.request.headers["Content-Type"], call.request.contentLength())?.let { return Parsed.Refused(it) }
        val bytes = call.receiveChannel().readRemaining(MAX_BYTES + 1L).readByteArray()
        return parse(bytes, names)
    }

    /** The reason a request with this content type and declared length is not read at all, or null. */
    fun refusal(contentType: String?, declaredLength: Long?): Refusal? {
        if (!isFormType(contentType)) return Refusal.NOT_A_FORM
        if (declaredLength != null && declaredLength > MAX_BYTES) return Refusal.TOO_LARGE
        return null
    }

    fun parse(body: ByteArray, names: Set<String>): Parsed {
        if (body.size > MAX_BYTES) return Parsed.Refused(Refusal.TOO_LARGE)
        val values = HashMap<String, String>()
        val text = body.toString(Charsets.UTF_8)
        if (text.isEmpty()) return Parsed.Fields(values)
        for (pair in text.split('&')) {
            if (pair.isEmpty()) continue
            val name: String
            val value: String
            try {
                name = URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8)
                value = URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                return Parsed.Refused(Refusal.MALFORMED)
            }
            if (name !in names) continue
            if (values.put(name, value) != null) return Parsed.Refused(Refusal.MALFORMED)
        }
        return Parsed.Fields(values)
    }

    private fun isFormType(header: String?): Boolean {
        if (header == null) return false
        val parts = header.split(';').map { it.trim() }
        if (!parts.first().equals(FORM_TYPE, ignoreCase = true)) return false
        val charset = parts.drop(1).firstOrNull { it.startsWith("charset=", ignoreCase = true) } ?: return true
        return charset.substringAfter('=').trim().trim('"').equals("utf-8", ignoreCase = true)
    }
}
