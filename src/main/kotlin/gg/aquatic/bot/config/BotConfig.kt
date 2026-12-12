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
    val logLevel: LogLevel = LogLevel.DEFAULT,
    val panel: PanelConfig? = null,
) {
    override fun toString(): String =
        "BotConfig(guildId=$guildId, databaseUrl=$databaseUrl, databaseUser=$databaseUser, " +
            "httpHost=$httpHost, httpPort=$httpPort, poolSize=$poolSize, logLevel=$logLevel, panel=$panel, discordToken=<redacted>, databasePassword=<redacted>)"
}
