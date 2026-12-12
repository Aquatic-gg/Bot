package gg.aquatic.bot.config

data class BotConfig(
    val discordToken: String,
    val guildId: Long,
    val databaseUrl: String,
    val databaseUser: String,
    val databasePassword: String,
    val httpHost: String = "0.0.0.0",
    val httpPort: Int = 8080,
    val poolSize: Int = 5,
    val databaseSocketTimeoutSeconds: Int = DEFAULT_SOCKET_TIMEOUT_SECONDS,
    val logLevel: LogLevel = LogLevel.DEFAULT,
    val auditRetentionDays: Int? = null,
) {
    companion object {
        const val DEFAULT_SOCKET_TIMEOUT_SECONDS = 30
    }

    override fun toString(): String =
        "BotConfig(guildId=$guildId, databaseUrl=$databaseUrl, databaseUser=$databaseUser, " +
            "httpHost=$httpHost, httpPort=$httpPort, poolSize=$poolSize, databaseSocketTimeoutSeconds=$databaseSocketTimeoutSeconds, logLevel=$logLevel, auditRetentionDays=$auditRetentionDays, discordToken=<redacted>, databasePassword=<redacted>)"
}
