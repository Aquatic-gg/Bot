package gg.aquatic.bot.config

import java.net.URI
import java.net.URISyntaxException

object ApiEnvConfig {
    const val HTTP_TRUST_PROXY = "HTTP_TRUST_PROXY"
    const val REBUILD_HOOK_URL = "REBUILD_HOOK_URL"
    const val REBUILD_HOOK_SECRET = "REBUILD_HOOK_SECRET"

    const val MIN_SECRET_BYTES = 32
    private const val MAX_SECRET_LENGTH = 256
    private const val MAX_URL_LENGTH = 2048

    /** The two hook variables work as a group; a partly set group adds a problem naming the one that is missing. */
    fun load(env: Map<String, String>, problems: MutableList<String>): ApiConfig {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        val trustProxy = when (value(HTTP_TRUST_PROXY)?.lowercase()) {
            null, "false" -> false
            "true" -> true
            else -> {
                problems += "$HTTP_TRUST_PROXY must be true or false"
                false
            }
        }
        return ApiConfig(trustProxy, hook(value(REBUILD_HOOK_URL), value(REBUILD_HOOK_SECRET), problems))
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
