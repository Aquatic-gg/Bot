package gg.aquatic.bot.panel.web

import io.ktor.http.Cookie
import io.ktor.server.application.ApplicationCall
import io.ktor.util.date.GMTDate

/** The two panel cookies. Both use the `__Host-` prefix: Secure, Path=/, no Domain, so no sibling host can set them. */
object PanelCookies {
    const val SESSION = "__Host-panel-session"
    const val LOGIN = "__Host-panel-login"
    const val SESSION_MAX_AGE_SECONDS = 8 * 60 * 60
    const val LOGIN_MAX_AGE_SECONDS = 10 * 60
    private const val MAX_VALUE_LENGTH = 128
    private val sameSite = mapOf("SameSite" to "Lax")

    /** The cookie value, or null when absent, empty or longer than any token the panel issues. */
    fun read(call: ApplicationCall, name: String): String? =
        call.request.cookies[name]?.takeIf { it.isNotEmpty() && it.length <= MAX_VALUE_LENGTH }

    fun set(call: ApplicationCall, name: String, value: String, maxAgeSeconds: Int) {
        call.response.cookies.append(cookie(name, value, maxAgeSeconds, null))
    }

    fun clear(call: ApplicationCall, name: String) {
        call.response.cookies.append(cookie(name, "", 0, GMTDate.START))
    }

    private fun cookie(name: String, value: String, maxAgeSeconds: Int, expires: GMTDate?) = Cookie(
        name = name,
        value = value,
        maxAge = maxAgeSeconds,
        expires = expires,
        path = "/",
        secure = true,
        httpOnly = true,
        extensions = sameSite,
    )
}
