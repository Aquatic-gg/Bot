package gg.aquatic.bot.config

import java.net.URI
import java.net.URISyntaxException
import java.util.Base64

object ApiEnvConfig {
    const val REBUILD_HOOK_URL = "REBUILD_HOOK_URL"
    const val REBUILD_HOOK_SECRET = "REBUILD_HOOK_SECRET"
    const val BOT_API_KEYS = "BOT_API_KEYS"

    const val MIN_SECRET_BYTES = 32
    private const val MAX_KEYS = 5
    private val KEY_ID = Regex("[a-z0-9-]{1,32}")
    private const val MAX_SECRET_LENGTH = 256
    private const val MAX_URL_LENGTH = 2048

    /**
     * The two hook variables work as a group; a partly set group adds a problem naming the one that is missing.
     * The API checks staff against the role mapping: [staffConfigured] says it is readable, [staffMappingSet] that a
     * mapping variable is set at all (an unreadable one has already reported its own problem).
     */
    fun load(env: Map<String, String>, problems: MutableList<String>, staffConfigured: Boolean, staffMappingSet: Boolean = staffConfigured): ApiConfig {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        // One setting for the panel login limit and the API limits; the panel group may already have reported an unreadable value.
        val trustProblems = mutableListOf<String>()
        val trustProxy = PanelEnvConfig.trustProxy(value(PanelEnvConfig.PANEL_TRUST_PROXY), trustProblems)
        problems += trustProblems.filterNot { it in problems }
        return ApiConfig(
            trustProxy,
            hook(value(REBUILD_HOOK_URL), value(REBUILD_HOOK_SECRET), problems),
            serviceKeys(value(BOT_API_KEYS), staffConfigured || staffMappingSet, problems),
        )
    }

    /** `id:secret;id:secret`, the secret in base64url. A problem names the entry by position, never by content. */
    private fun serviceKeys(raw: String?, staffConfigured: Boolean, problems: MutableList<String>): ServiceKeys? {
        if (raw == null) return null
        val before = problems.size
        if (!staffConfigured) problems += "$BOT_API_KEYS requires ${StaffEnvConfig.STAFF_ROLE_PERMISSIONS}: writers are checked against its roles"
        val entries = raw.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        if (entries.isEmpty()) problems += "$BOT_API_KEYS lists no key"
        if (entries.size > MAX_KEYS) problems += "$BOT_API_KEYS must not list more than $MAX_KEYS keys"
        val secrets = LinkedHashMap<String, ByteArray>()
        entries.take(MAX_KEYS).forEachIndexed { index, entry ->
            val id = entry.substringBefore(':')
            val secret = entry.substringAfter(':', "")
            val bytes = decode(secret)
            when {
                !KEY_ID.matches(id) -> problems += "$BOT_API_KEYS entry ${index + 1} needs an id of 1 to 32 characters: a-z, 0-9 and dashes"
                id in secrets -> problems += "$BOT_API_KEYS entry ${index + 1} repeats an id"
                bytes == null || secret.isEmpty() || secret.length > MAX_SECRET_LENGTH ->
                    problems += "$BOT_API_KEYS entry ${index + 1} needs a base64url secret after the colon"
                bytes.size < MIN_SECRET_BYTES -> problems += "$BOT_API_KEYS entry ${index + 1} has a secret under $MIN_SECRET_BYTES bytes"
                else -> secrets[id] = bytes
            }
        }
        return if (problems.size > before) null else ServiceKeys(secrets)
    }

    private fun decode(secret: String): ByteArray? = try {
        Base64.getUrlDecoder().decode(secret)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun hook(url: String?, secret: String?, problems: MutableList<String>): RebuildHookConfig? {
        if (url == null && secret == null) return null
        val before = problems.size
        if (url == null) problems += "$REBUILD_HOOK_URL is required when $REBUILD_HOOK_SECRET is set"
        if (secret == null) problems += "$REBUILD_HOOK_SECRET is required when $REBUILD_HOOK_URL is set"
        if (url != null) urlProblem(url)?.let { problems += "$REBUILD_HOOK_URL $it" }
        if (secret != null) secretProblem(secret)?.let { problems += "$REBUILD_HOOK_SECRET $it" }
        return if (problems.size > before || url == null || secret == null) null else RebuildHookConfig(url, secret)
    }

    private fun urlProblem(raw: String): String? {
        val uri = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            return "must be an http or https URL"
        }
        return when {
            raw.length > MAX_URL_LENGTH -> "must not be longer than $MAX_URL_LENGTH characters"
            uri.scheme?.lowercase() != "https" && uri.scheme?.lowercase() != "http" -> "must start with https:// or http://"
            uri.host.isNullOrEmpty() -> "must contain a host"
            uri.userInfo != null -> "must not contain credentials, the signature proves the sender"
            uri.rawFragment != null -> "must not contain a fragment"
            else -> null
        }
    }

    private fun secretProblem(secret: String): String? = when {
        secret.length > MAX_SECRET_LENGTH || secret.any { it.isWhitespace() || it.isISOControl() } ->
            "must be 1 to $MAX_SECRET_LENGTH characters without whitespace"
        secret.toByteArray(Charsets.UTF_8).size < MIN_SECRET_BYTES -> "must be at least $MIN_SECRET_BYTES bytes"
        else -> null
    }
}
