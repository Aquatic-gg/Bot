package gg.aquatic.bot.config

import java.net.URI
import java.net.URISyntaxException

object PanelEnvConfig {
    const val PANEL_BASE_URL = "PANEL_BASE_URL"
    const val DISCORD_CLIENT_ID = "DISCORD_CLIENT_ID"
    const val DISCORD_CLIENT_SECRET = "DISCORD_CLIENT_SECRET"
    const val PANEL_TRUST_PROXY = "PANEL_TRUST_PROXY"

    private const val MAX_SECRET_LENGTH = 128
    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "[::1]")
    private val GROUP = listOf(PANEL_BASE_URL, DISCORD_CLIENT_ID, DISCORD_CLIENT_SECRET)

    /**
     * Returns null when none of the panel variables is set; a partly set group adds a problem per missing name.
     * Signing in checks the roles of [staff], so a panel without it is a problem.
     */
    fun load(env: Map<String, String>, staff: StaffConfig?, problems: MutableList<String>): PanelConfig? {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        if (GROUP.all { value(it) == null }) return null
        val missing = GROUP.filter { value(it) == null }
        if (missing.isNotEmpty()) {
            missing.forEach { problems += "$it is required when the panel is configured" }
            return null
        }

        val before = problems.size
        val baseUrl = baseUrl(value(PANEL_BASE_URL).orEmpty(), problems)
        val clientId = value(DISCORD_CLIENT_ID)?.toLongOrNull()?.takeIf { it > 0 }
        if (clientId == null) problems += "$DISCORD_CLIENT_ID must be a positive whole number"
        val secret = value(DISCORD_CLIENT_SECRET).orEmpty()
        if (secret.length > MAX_SECRET_LENGTH || secret.any { it.isWhitespace() || it.isISOControl() }) {
            problems += "$DISCORD_CLIENT_SECRET must be 1 to $MAX_SECRET_LENGTH characters without whitespace"
        }
        val trustProxy = trustProxy(value(PANEL_TRUST_PROXY), problems)

        if (staff == null) {
            // A mapping that is set but unreadable has already reported its own problem.
            val mappingSet = listOf(StaffEnvConfig.STAFF_ROLE_PERMISSIONS, StaffEnvConfig.PANEL_ROLE_PERMISSIONS).any { value(it) != null }
            if (!mappingSet) problems += "${StaffEnvConfig.STAFF_ROLE_PERMISSIONS} is required when the panel is configured"
            return null
        }
        if (problems.size > before || baseUrl == null || clientId == null) return null
        return PanelConfig(baseUrl, clientId, secret, staff.rolePermissions, trustProxy)
    }

    private fun baseUrl(raw: String, problems: MutableList<String>): String? {
        val problem = baseUrlProblem(raw)
        if (problem != null) {
            problems += "$PANEL_BASE_URL $problem"
            return null
        }
        val uri = URI(raw)
        val scheme = uri.scheme.lowercase()
        val defaultPort = if (scheme == "https") 443 else 80
        val port = uri.port.takeIf { it != -1 && it != defaultPort }
        return "$scheme://${uri.host.lowercase()}${port?.let { ":$it" }.orEmpty()}"
    }

    private fun baseUrlProblem(raw: String): String? {
        val uri = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            return "must be an origin such as https://panel.example"
        }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        return when {
            scheme != "https" && scheme != "http" -> "must start with https://"
            host == null -> "must contain a host"
            uri.userInfo != null -> "must not contain credentials"
            uri.path.orEmpty().isNotEmpty() && uri.path != "/" || '?' in raw || '#' in raw ->
                "must be an origin without path, query or fragment"
            scheme == "http" && host !in LOCAL_HOSTS -> "must use https unless it points to localhost"
            else -> null
        }
    }

    internal fun trustProxy(raw: String?, problems: MutableList<String>): Boolean =
        when (raw?.lowercase()) {
            null, "false" -> false
            "true" -> true
            else -> {
                problems += "$PANEL_TRUST_PROXY must be true or false"
                false
            }
        }
}
