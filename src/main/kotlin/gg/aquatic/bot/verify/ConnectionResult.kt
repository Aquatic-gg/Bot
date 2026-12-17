package gg.aquatic.bot.verify

internal enum class ConnectionResult {
    VERIFIED,
    NO_LICENSE,
    RATE_LIMITED,
    FAILED,
}
