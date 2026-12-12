package gg.aquatic.bot.panel.auth

/** A failed call to Discord's OAuth endpoints; carries the HTTP status and a fixed reason, never a body, code or token. */
class DiscordOAuthException(val status: Int?, reason: String) :
    Exception("Discord OAuth failed: $reason" + (status?.let { " (status $it)" } ?: ""))
