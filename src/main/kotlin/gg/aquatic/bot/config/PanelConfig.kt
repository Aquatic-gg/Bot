package gg.aquatic.bot.config

import gg.aquatic.bot.panel.auth.Permission

data class PanelConfig(
    val baseUrl: String,
    val clientId: Long,
    val clientSecret: String,
    val rolePermissions: Map<Long, Set<Permission>>,
    val trustProxy: Boolean = false,
) {
    val origin: String get() = baseUrl.trimEnd('/')
    val redirectUri: String get() = "$origin/panel/auth/callback"
    val https: Boolean get() = baseUrl.startsWith("https://")

    /** An https panel is reached through a proxy; without trusting it every visitor is keyed as the proxy's address. */
    val proxyLikelyUntrusted: Boolean get() = https && !trustProxy

    override fun toString(): String =
        "PanelConfig(baseUrl=$baseUrl, clientId=$clientId, roles=${rolePermissions.size}, " +
            "trustProxy=$trustProxy, clientSecret=<redacted>)"
}
