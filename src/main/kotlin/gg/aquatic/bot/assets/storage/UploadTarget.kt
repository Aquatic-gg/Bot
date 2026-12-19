package gg.aquatic.bot.assets.storage

import java.net.URI
import java.time.Instant

/** A presigned PUT: the client sends exactly [headers] to [url] before [expiresAt]. */
data class UploadTarget(val url: URI, val headers: Map<String, String>, val expiresAt: Instant) {
    override fun toString(): String = "UploadTarget(expiresAt=$expiresAt)"
}
