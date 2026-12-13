package gg.aquatic.bot.stats.source

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * Reads a staff-typed version source into a [SourceRef] when it is the page or the API address of a known marketplace,
 * and into nothing otherwise. The URL is never fetched; only the id or name taken from it is used, to build the provider's API address.
 */
object SourceRefs {
    private const val HTTPS = "https"
    private const val MAX_URL_LENGTH = 300

    // The optional trailing segments allow /updates, /reviews and the like, but no dot, so no ".." can pass.
    private const val TAIL = "(?:/[A-Za-z0-9_-]{1,64})*/?"
    private val RESOURCE = Regex("/resources/(?:[A-Za-z0-9_-]{1,100}\\.)?([0-9]{1,9})$TAIL")
    private val MODRINTH = Regex("/(?:plugin|mod|datapack|modpack|resourcepack|shader)/([A-Za-z0-9_-]{1,64})$TAIL")
    private val GITHUB = Regex("/([A-Za-z0-9](?:[A-Za-z0-9-]{0,38}))/([A-Za-z0-9_][A-Za-z0-9._-]{0,99})(?:/releases(?:/latest)?)?/?")

    // The API addresses products were given under the earlier "any https source" contract; only the id is taken from them.
    private val SPIGET_PATH = Regex("/v2/resources/([1-9][0-9]{0,8})$TAIL")
    private val BUILTBYBIT_PATH = Regex("/v1/resources/([1-9][0-9]{0,8})$TAIL")
    private val MODRINTH_PATH = Regex("/v2/project/([A-Za-z0-9_-]{1,64})$TAIL")
    private const val SPIGET_API = "api.spiget.org"
    private const val BUILTBYBIT_API = "api.builtbybit.com"
    private const val MODRINTH_API = "api.modrinth.com"
    private const val GITHUB_API = "api.github.com"

    private val SPIGOT_HOSTS = setOf("spigotmc.org", "www.spigotmc.org")
    private val BUILTBYBIT_HOSTS = setOf("builtbybit.com", "www.builtbybit.com")
    private val MODRINTH_HOSTS = setOf("modrinth.com", "www.modrinth.com")
    private val GITHUB_HOSTS = setOf("github.com", "www.github.com")

    fun parse(versionSource: String?): SourceRef? {
        val text = versionSource?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_URL_LENGTH } ?: return null
        val uri = try {
            URI(text)
        } catch (_: URISyntaxException) {
            return null
        }
        if (uri.scheme != HTTPS || uri.rawUserInfo != null || uri.port != -1) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val path = uri.rawPath.orEmpty()
        return when (host) {
            in SPIGOT_HOSTS -> resourceId(path)?.let(SourceRef::Spiget)
            in BUILTBYBIT_HOSTS -> resourceId(path)?.let(SourceRef::BuiltByBit)
            in MODRINTH_HOSTS -> MODRINTH.matchEntire(path)?.let { SourceRef.Modrinth(it.groupValues[1]) }
            in GITHUB_HOSTS -> github(path)
            SPIGET_API -> SPIGET_PATH.matchEntire(path)?.let { SourceRef.Spiget(it.groupValues[1].toLong()) }
            BUILTBYBIT_API -> BUILTBYBIT_PATH.matchEntire(path)?.let { SourceRef.BuiltByBit(it.groupValues[1].toLong()) }
            MODRINTH_API -> MODRINTH_PATH.matchEntire(path)?.let { SourceRef.Modrinth(it.groupValues[1]) }
            GITHUB_API -> path.removePrefix("/repos").takeIf { it != path }?.let(::github)
            else -> null
        }
    }

    private fun resourceId(path: String): Long? =
        RESOURCE.matchEntire(path)?.groupValues?.get(1)?.toLong()?.takeIf { it > 0 }

    private fun github(path: String): SourceRef.GitHub? {
        val match = GITHUB.matchEntire(path) ?: return null
        val repo = match.groupValues[2].removeSuffix(".git")
        if (repo.isEmpty() || repo.endsWith(".")) return null
        return SourceRef.GitHub(match.groupValues[1], repo)
    }
}
