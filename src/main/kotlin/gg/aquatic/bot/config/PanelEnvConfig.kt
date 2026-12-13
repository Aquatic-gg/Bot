package gg.aquatic.bot.config

import gg.aquatic.bot.panel.auth.Permission
import java.net.URI
import java.net.URISyntaxException

object PanelEnvConfig {
    const val PANEL_BASE_URL = "PANEL_BASE_URL"
    const val DISCORD_CLIENT_ID = "DISCORD_CLIENT_ID"
    const val DISCORD_CLIENT_SECRET = "DISCORD_CLIENT_SECRET"
    const val PANEL_ROLE_PERMISSIONS = "PANEL_ROLE_PERMISSIONS"
    const val PANEL_TRUST_PROXY = "PANEL_TRUST_PROXY"

    private const val WILDCARD = "*"
    private const val MAX_ROLES = 50
    private const val MAX_SECRET_LENGTH = 128
    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "[::1]")
    private val GROUP = listOf(PANEL_BASE_URL, DISCORD_CLIENT_ID, DISCORD_CLIENT_SECRET, PANEL_ROLE_PERMISSIONS)

    /** Returns null when none of the panel variables is set; a partly set group adds a problem per missing name. */
    fun load(env: Map<String, String>, guildId: Long?, problems: MutableList<String>): PanelConfig? {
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
        val roles = rolePermissions(value(PANEL_ROLE_PERMISSIONS).orEmpty(), guildId, problems)
        val trustProxy = trustProxy(value(PANEL_TRUST_PROXY), problems)

        if (problems.size > before || baseUrl == null || clientId == null) return null
        return PanelConfig(baseUrl, clientId, secret, roles, trustProxy)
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

    private fun rolePermissions(raw: String, guildId: Long?, problems: MutableList<String>): Map<Long, Set<Permission>> {
        val entries = raw.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        if (entries.isEmpty()) {
            problems += "$PANEL_ROLE_PERMISSIONS lists no role"
            return emptyMap()
        }
        if (entries.size > MAX_ROLES) {
            problems += "$PANEL_ROLE_PERMISSIONS must not list more than $MAX_ROLES roles"
            return emptyMap()
        }
        val roles = linkedMapOf<Long, Set<Permission>>()
        entries.forEachIndexed { index, entry ->
            fun problem(text: String) {
                problems += "$PANEL_ROLE_PERMISSIONS entry ${index + 1} $text"
            }

            val roleRaw = entry.substringBefore(':').trim()
            val role = roleRaw.toLongOrNull()?.takeIf { it > 0 }
            val keys = entry.substringAfter(':', "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
            when {
                ':' !in entry || role == null -> problem("must start with a numeric role id followed by ':'")
                role == guildId -> problem("must not use the guild id, that is the @everyone role")
                role in roles -> problem("repeats a role id")
                keys.isEmpty() -> problem("lists no permission")
                else -> {
                    val permissions = permissions(keys)
                    if (permissions == null) problem("lists an unknown permission") else roles[role] = permissions
                }
            }
        }
        return roles
    }

    private fun permissions(keys: List<String>): Set<Permission>? {
        val result = linkedSetOf<Permission>()
        for (key in keys) {
            if (key == WILDCARD) result += Permission.entries else result += Permission.fromKey(key) ?: return null
        }
        return result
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
