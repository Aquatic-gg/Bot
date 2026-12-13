package gg.aquatic.bot.analysis.source

import java.net.URI
import java.net.URISyntaxException

/** Recognizes a mclo.gs log link strictly, so the address that is fetched is always built from a constant and the id. */
object MclogsLink {
    const val RAW_BASE = "https://api.mclo.gs/1/raw/"
    const val RAW_HOST = "api.mclo.gs"

    private val HOSTS = setOf("mclo.gs", "www.mclo.gs")
    private val PATH = Regex("/([A-Za-z0-9]{1,32})")

    /** The log [text] links to, or null unless it is exactly an `https://mclo.gs/<id>` link. */
    fun parse(text: String): TextSource.Mclogs? {
        val uri = try {
            URI(text.trim())
        } catch (_: URISyntaxException) {
            return null
        }
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        if (uri.host?.lowercase() !in HOSTS) return null
        val id = PATH.matchEntire(uri.rawPath ?: return null)?.groupValues?.get(1) ?: return null
        return TextSource.Mclogs(id)
    }
}
