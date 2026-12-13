package gg.aquatic.bot.config

import java.net.URI

/** Where the signed registry-change notification goes. [secret] is the HMAC key, its UTF-8 bytes. */
data class RebuildHookConfig(val url: String, val secret: String) {
    val host: String get() = URI(url).host.orEmpty()

    override fun toString(): String = "RebuildHookConfig(host=$host, secret=<redacted>)"
}
