package gg.aquatic.bot.api.read

import java.security.MessageDigest
import java.util.Base64

object ETags {
    /** A strong validator: the same bytes always give the same tag, different bytes a different one. */
    fun strong(body: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(body)
        return "\"" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest) + "\""
    }

    /** `If-None-Match` uses weak comparison: `*` matches anything, a `W/` prefix is ignored, entries are comma separated. */
    fun matches(ifNoneMatch: String?, etag: String): Boolean {
        if (ifNoneMatch == null) return false
        return ifNoneMatch.split(',').map { it.trim() }.any { candidate ->
            candidate == "*" || candidate.removePrefix("W/") == etag
        }
    }
}
