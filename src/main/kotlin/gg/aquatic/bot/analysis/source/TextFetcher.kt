package gg.aquatic.bot.analysis.source

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.AnalysisLimits
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URISyntaxException
import kotlin.time.Duration.Companion.seconds

/**
 * Reads the text of a [TextSource]. Only fixed hosts are ever asked (Discord's attachment CDN and mclo.gs' raw endpoint),
 * over https, without following a redirect, for at most [AnalysisLimits.MAX_BYTES] bytes and 5 seconds. Failures are
 * logged by host and exception class only: the content belongs to the user and is never logged.
 */
class TextFetcher(client: HttpClient) {
    private val client = client.config { followRedirects = false }
    private val logger = LoggerFactory.getLogger(TextFetcher::class.java)

    /** Releases the client derived from the one given; the given client and its engine stay the caller's to close. */
    fun close() {
        client.close()
    }

    /** The text of [source] within the limits, or null when it could not be read, was refused or is binary. */
    suspend fun fetch(source: TextSource): AnalysisInput? = when (source) {
        is TextSource.Pasted -> AnalysisInput.of(source.label, source.text.toByteArray(Charsets.UTF_8))
        is TextSource.Mclogs -> download(source.label, MclogsLink.RAW_BASE + source.id)
        is TextSource.Attachment -> when {
            !attachmentAllowed(source.url, source.isYaml) -> null
            source.isYaml -> download(source.name, source.url, source.size)
            else -> download(source.name, source.url)
        }
    }

    suspend fun fetchComplete(source: TextSource.Attachment): AnalysisInput? {
        if (!hasTextExtension(source.name) || !attachmentAllowed(source.url, false)) return null
        if (source.size !in 1L..AnalysisLimits.YAML_BYTES.toLong()) return null
        return download(source.name, source.url, source.size)?.takeUnless { it.truncated }
    }

    private suspend fun download(name: String, url: String, expectedSize: Long? = null): AnalysisInput? = try {
        withTimeoutOrNull(TIMEOUT) {
            client.prepareGet(url).execute { response ->
                if (response.status.value != 200) return@execute null
                val limit = if (expectedSize == null) AnalysisLimits.MAX_BYTES else AnalysisLimits.YAML_BYTES
                val bytes = response.bodyAsChannel().readRemaining(limit + 1L).readByteArray()
                if (expectedSize != null && (bytes.size > limit || bytes.size.toLong() != expectedSize)) {
                    return@execute AnalysisInput(name, emptyList(), truncated = true)
                }
                AnalysisInput.of(name, bytes)
            }
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        logger.warn("Reading a text from {} failed ({})", host(url), failure.javaClass.simpleName)
        null
    }

    private fun host(url: String): String? = try {
        URI(url).host
    } catch (_: URISyntaxException) {
        null
    }

    internal companion object {
        val TIMEOUT = 5.seconds
        val ATTACHMENT_HOSTS = setOf("cdn.discordapp.com", "media.discordapp.net")
        val EXTENSIONS = setOf("log", "txt")

        fun attachmentAllowed(url: String, yaml: Boolean): Boolean {
            val uri = try {
                URI(url)
            } catch (_: URISyntaxException) {
                return false
            }
            if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1) return false
            if (uri.host?.lowercase() !in ATTACHMENT_HOSTS) return false
            val path = uri.path.orEmpty()
            return if (yaml) hasYamlExtension(path) else hasTextExtension(path)
        }

        fun hasTextExtension(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

        fun hasYamlExtension(name: String): Boolean = name.endsWith(".yml", true) || name.endsWith(".yaml", true)
    }
}
