package gg.aquatic.bot.config

data class BotConfig(
    val discordToken: String,
    val guildId: Long,
    val databaseUrl: String,
    val databaseUser: String,
    val databasePassword: String,
    val migrationUser: String? = null,
    val migrationPassword: String? = null,
    val httpHost: String = "0.0.0.0",
    val httpPort: Int = 8080,
    val poolSize: Int = 5,
    val databaseSocketTimeoutSeconds: Int = DEFAULT_SOCKET_TIMEOUT_SECONDS,
    val logLevel: LogLevel = LogLevel.DEFAULT,
    val auditRetentionDays: Int? = null,
    val reconcileIntervalMinutes: Int = DEFAULT_RECONCILE_INTERVAL_MINUTES,
    val customerRoleId: Long? = null,
    val staff: StaffConfig? = null,
    val tickets: TicketConfig? = null,
    val api: ApiConfig = ApiConfig(),
    val warnings: List<String> = emptyList(),
    val stats: StatsConfig = StatsConfig(),
    val showcase: ShowcaseConfig? = null,
    val release: ReleaseConfig? = null,
    val marketplace: MarketplaceConfig = MarketplaceConfig(),
    val verify: VerifyConfig? = null,
    val reviewFeed: ReviewFeedConfig? = null,
    val helpForumIds: Set<Long> = emptySet(),
    val assets: AssetConfig = AssetConfig(),
) {
    companion object {
        const val DEFAULT_SOCKET_TIMEOUT_SECONDS = 30
        const val DEFAULT_RECONCILE_INTERVAL_MINUTES = 60
    }

    override fun toString(): String =
        "BotConfig(guildId=$guildId, databaseUrl=$databaseUrl, databaseUser=$databaseUser, migrationUser=$migrationUser, " +
            "httpHost=$httpHost, httpPort=$httpPort, poolSize=$poolSize, databaseSocketTimeoutSeconds=$databaseSocketTimeoutSeconds, logLevel=$logLevel, auditRetentionDays=$auditRetentionDays, reconcileIntervalMinutes=$reconcileIntervalMinutes, customerRoleId=$customerRoleId, staff=${staff?.rolePermissions?.size}, tickets=$tickets, api=$api, stats=$stats, showcase=$showcase, release=$release, marketplace=$marketplace, verify=$verify, reviewFeed=$reviewFeed, assets=$assets, discordToken=<redacted>, databasePassword=<redacted>, migrationPassword=<redacted>)"
}
