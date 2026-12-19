package gg.aquatic.bot.config

object EnvConfig {
    const val DISCORD_TOKEN = "DISCORD_TOKEN"
    const val DISCORD_GUILD_ID = "DISCORD_GUILD_ID"
    const val DATABASE_URL = "DATABASE_URL"
    const val DATABASE_USER = "DATABASE_USER"
    const val DATABASE_PASSWORD = "DATABASE_PASSWORD"
    const val DATABASE_MIGRATION_USER = "DATABASE_MIGRATION_USER"
    const val DATABASE_MIGRATION_PASSWORD = "DATABASE_MIGRATION_PASSWORD"
    const val HTTP_HOST = "HTTP_HOST"
    const val HTTP_PORT = "HTTP_PORT"
    const val DATABASE_POOL_SIZE = "DATABASE_POOL_SIZE"
    const val DATABASE_SOCKET_TIMEOUT_SECONDS = "DATABASE_SOCKET_TIMEOUT_SECONDS"
    const val LOG_LEVEL = "LOG_LEVEL"
    const val AUDIT_RETENTION_DAYS = "AUDIT_RETENTION_DAYS"
    const val RECONCILE_INTERVAL_MINUTES = "RECONCILE_INTERVAL_MINUTES"
    const val CUSTOMER_ROLE_ID = "CUSTOMER_ROLE_ID"

    private const val JDBC_PREFIX = "jdbc:postgresql://"
    private val CREDENTIAL_PARAMETERS = listOf("user", "password", "sslpassword")
    internal val ROLE_NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,62}")
    private val PORTS = 1..65535
    private val POOL_SIZES = 1..50
    private val SOCKET_TIMEOUTS = 1..3600
    private val RETENTION_DAYS = 30..3650
    private val RECONCILE_MINUTES = 5..1440

    fun load(env: Map<String, String>): BotConfig {
        val problems = mutableListOf<String>()

        fun required(name: String): String? {
            val value = env[name]?.trim()
            if (value.isNullOrEmpty()) {
                problems += "$name is required"
                return null
            }
            return value
        }

        fun optionalNumber(name: String, range: IntRange): Int? {
            val raw = env[name]?.trim()
            if (raw.isNullOrEmpty()) return null
            val value = raw.toIntOrNull()
            if (value == null || value !in range) {
                problems += "$name must be a whole number from ${range.first} to ${range.last}"
                return null
            }
            return value
        }

        fun number(name: String, default: Int, range: IntRange): Int = optionalNumber(name, range) ?: default

        fun logLevel(): LogLevel {
            val raw = env[LOG_LEVEL]?.trim()
            if (raw.isNullOrEmpty()) return LogLevel.DEFAULT
            return LogLevel.parse(raw) ?: LogLevel.DEFAULT.also {
                problems += "$LOG_LEVEL must be one of ${LogLevel.entries.joinToString(", ")}"
            }
        }

        val token = required(DISCORD_TOKEN)
        val guildRaw = required(DISCORD_GUILD_ID)
        val guildId = guildRaw?.toLongOrNull()?.takeIf { it > 0 }
        if (guildRaw != null && guildId == null) problems += "$DISCORD_GUILD_ID must be a positive whole number"

        val url = required(DATABASE_URL)
        if (url != null) urlProblem(url)?.let { problems += "$DATABASE_URL $it" }
        val user = required(DATABASE_USER)
        val password = required(DATABASE_PASSWORD)
        val migrationUser = env[DATABASE_MIGRATION_USER]?.trim().takeUnless { it.isNullOrEmpty() }
        val migrationPassword = env[DATABASE_MIGRATION_PASSWORD]?.trim().takeUnless { it.isNullOrEmpty() }
        if (migrationUser != null && migrationPassword == null) {
            problems += "$DATABASE_MIGRATION_PASSWORD is required when $DATABASE_MIGRATION_USER is set"
        }
        if (migrationPassword != null && migrationUser == null) {
            problems += "$DATABASE_MIGRATION_USER is required when $DATABASE_MIGRATION_PASSWORD is set"
        }
        if (migrationUser != null && migrationPassword != null && user != null) {
            if (migrationUser == user) problems += "$DATABASE_MIGRATION_USER must differ from $DATABASE_USER"
            if (!ROLE_NAME.matches(user)) {
                problems += "$DATABASE_USER must match ${ROLE_NAME.pattern} when $DATABASE_MIGRATION_USER is set"
            }
        }

        val host = env[HTTP_HOST]?.trim().takeUnless { it.isNullOrEmpty() } ?: "0.0.0.0"
        val port = number(HTTP_PORT, 8080, PORTS)
        val poolSize = number(DATABASE_POOL_SIZE, 5, POOL_SIZES)
        val socketTimeout = number(DATABASE_SOCKET_TIMEOUT_SECONDS, BotConfig.DEFAULT_SOCKET_TIMEOUT_SECONDS, SOCKET_TIMEOUTS)
        val auditRetentionDays = optionalNumber(AUDIT_RETENTION_DAYS, RETENTION_DAYS)
        val reconcileMinutes = number(RECONCILE_INTERVAL_MINUTES, BotConfig.DEFAULT_RECONCILE_INTERVAL_MINUTES, RECONCILE_MINUTES)
        val customerRaw = env[CUSTOMER_ROLE_ID]?.trim().takeUnless { it.isNullOrEmpty() }
        val customerRoleId = customerRaw?.toLongOrNull()?.takeIf { it > 0 }
        if (customerRaw != null && customerRoleId == null) problems += "$CUSTOMER_ROLE_ID must be a positive whole number"
        val logLevel = logLevel()

        val warnings = mutableListOf<String>()
        LegacyEnvKeys.warning(env)?.let { warnings += it }
        val staff = StaffEnvConfig.load(env, guildId, problems)
        val tickets = TicketEnvConfig.load(env, problems)
        val api = ApiEnvConfig.load(env, problems, StaffEnvConfig.isSet(env))
        val stats = StatsEnvConfig.load(env, problems)
        val marketplace = MarketplaceEnvConfig.load(env, problems)
        val showcase = ShowcaseEnvConfig.load(env, problems, tickets?.channelId)
        val release = ReleaseEnvConfig.load(env, problems, tickets?.channelId, showcase?.channelId)
        val verify = VerifyEnvConfig.load(env, problems, tickets?.channelId, showcase?.channelId, release?.channelId)
        if (marketplace.oauth != null && (stats.builtByBitToken == null || verify == null)) {
            problems += "BuiltByBit OAuth requires BUILTBYBIT_API_TOKEN and VERIFY_REVIEW_CHANNEL_ID"
        }
        val reviewFeed = ReviewFeedEnvConfig.load(env, problems, tickets?.channelId, showcase?.channelId, release?.channelId, verify?.reviewChannelId)
        val assets = AssetEnvConfig.load(env, problems)

        val forums = SupportEnvConfig.load(env, problems)
        if (problems.isNotEmpty()) throw ConfigException(problems)
        return BotConfig(
            discordToken = token.orEmpty(),
            guildId = guildId ?: 0,
            databaseUrl = url.orEmpty(),
            databaseUser = user.orEmpty(),
            databasePassword = password.orEmpty(),
            migrationUser = migrationUser,
            migrationPassword = migrationPassword,
            httpHost = host,
            httpPort = port,
            poolSize = poolSize,
            databaseSocketTimeoutSeconds = socketTimeout,
            logLevel = logLevel,
            auditRetentionDays = auditRetentionDays,
            reconcileIntervalMinutes = reconcileMinutes,
            customerRoleId = customerRoleId,
            staff = staff,
            tickets = tickets,
            api = api,
            warnings = warnings,
            stats = stats,
            showcase = showcase,
            release = release,
            marketplace = marketplace,
            verify = verify,
            reviewFeed = reviewFeed,
            assets = assets,
            helpForumIds = forums,
        )
    }

    private fun urlProblem(url: String): String? {
        if (!url.startsWith(JDBC_PREFIX)) return "must start with $JDBC_PREFIX"
        val rest = url.substring(JDBC_PREFIX.length)
        val authority = rest.substringBefore('/').substringBefore('?')
        val query = rest.substringAfter('?', "").lowercase()
        val carriesCredentials = '@' in authority ||
            query.split('&', ';').any { parameter -> CREDENTIAL_PARAMETERS.any { parameter.startsWith("$it=") } }
        if (carriesCredentials) return "must not carry credentials, use $DATABASE_USER and $DATABASE_PASSWORD"
        // A URL parameter beats the pool's property, so it would silently override the configured timeout.
        val setsSocketTimeout = query.split('&', ';').any { it.startsWith("sockettimeout=") }
        return if (setsSocketTimeout) "must not set socketTimeout, use $DATABASE_SOCKET_TIMEOUT_SECONDS" else null
    }
}
