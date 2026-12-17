package gg.aquatic.bot.config

import java.net.URI

class BuiltByBitOAuth(val clientId: String, val secret: String, val redirect: String) {
    companion object {
        const val CALLBACK = "/oauth/builtbybit/callback"

        fun validRedirect(value: String): Boolean {
            val uri = runCatching { URI(value) }.getOrNull() ?: return false
            return value.length <= 256 && uri.host != null && uri.rawUserInfo == null &&
                uri.rawPath == CALLBACK && uri.rawQuery == null && uri.rawFragment == null &&
                (uri.port == -1 || uri.port in 1..65535) && !uri.rawAuthority.endsWith(':') &&
                (uri.scheme == "https" || (uri.scheme == "http" && uri.host == "127.0.0.1"))
        }
    }
}
