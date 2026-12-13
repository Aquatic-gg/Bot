package gg.aquatic.bot.panel.web

import io.ktor.http.HttpHeaders
import io.ktor.server.application.createRouteScopedPlugin

class SecurityHeadersConfig {
    /** Send Strict-Transport-Security; only true when the public base URL is https. */
    var hsts: Boolean = false
}

/** Adds the strict header set to every response of the route it is installed on, errors and static files included. */
val SecurityHeaders = createRouteScopedPlugin("PanelSecurityHeaders", ::SecurityHeadersConfig) {
    val hsts = pluginConfig.hsts
    onCall { call ->
        val headers = call.response.headers
        headers.append("Content-Security-Policy", CSP)
        headers.append("X-Content-Type-Options", "nosniff")
        headers.append("Referrer-Policy", "no-referrer")
        headers.append("Cross-Origin-Opener-Policy", "same-origin")
        headers.append(HttpHeaders.CacheControl, "no-store")
        if (hsts) headers.append(HttpHeaders.StrictTransportSecurity, "max-age=31536000")
    }
}

private const val CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' https://cdn.discordapp.com; " +
    "connect-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"
