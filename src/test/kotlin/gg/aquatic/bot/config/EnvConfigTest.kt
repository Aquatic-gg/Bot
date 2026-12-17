package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnvConfigTest {
    private val valid = mapOf(
        "DISCORD_TOKEN" to "token-sentinel-1",
        "DISCORD_GUILD_ID" to "123456789",
        "DATABASE_URL" to "jdbc:postgresql://db:5432/bot",
        "DATABASE_USER" to "bot",
        "DATABASE_PASSWORD" to "password-sentinel-2",
    )

    private fun problems(env: Map<String, String>): List<String> =
        assertFailsWith<ConfigException> { EnvConfig.load(env) }.problems

    @Test
    fun `oauth requires both verification and creator credentials and an exact redirect`() {
        val path = "/oauth/builtbybit/callback"
        val oauth = valid + mapOf(
            "BUILTBYBIT_CLIENT_ID" to "example",
            "BUILTBYBIT_CLIENT_SECRET" to "hidden-sentinel",
            "BUILTBYBIT_REDIRECT_URI" to "https://example.org$path",
            "BUILTBYBIT_API_TOKEN" to "creator",
            "VERIFY_REVIEW_CHANNEL_ID" to "777",
        )
        assertNull(EnvConfig.load(valid).marketplace.oauth)
        assertFalse("hidden-sentinel" in EnvConfig.load(oauth).marketplace.toString())
        for (key in oauth.keys - valid.keys) assertTrue(problems(oauth - key).isNotEmpty())
        for (uri in listOf("http://example.org$path", "https://a@b$path", "https://b$path?", "https://b$path#", "https://b/")) {
            assertFalse(problems(oauth + ("BUILTBYBIT_REDIRECT_URI" to uri)).joinToString().contains("hidden-sentinel"))
        }
        assertTrue(BuiltByBitOAuth.validRedirect("http://127.0.0.1:8080$path"))
    }

    @Test
    fun `load reads required values and applies defaults`() {
        val config = EnvConfig.load(valid)

        assertEquals(123456789L, config.guildId)
        assertEquals("0.0.0.0", config.httpHost)
        assertEquals(8080, config.httpPort)
        assertEquals(5, config.poolSize)
    }

    @Test
    fun `the database socket timeout defaults to 30 seconds and is configurable`() {
        assertEquals(30, EnvConfig.load(valid).databaseSocketTimeoutSeconds)
        assertEquals(30, EnvConfig.load(valid + ("DATABASE_SOCKET_TIMEOUT_SECONDS" to " ")).databaseSocketTimeoutSeconds)
        assertEquals(120, EnvConfig.load(valid + ("DATABASE_SOCKET_TIMEOUT_SECONDS" to "120")).databaseSocketTimeoutSeconds)
    }

    @Test
    fun `load lists every missing required variable by name`() {
        val problems = problems(emptyMap())

        val required = listOf("DISCORD_TOKEN", "DISCORD_GUILD_ID", "DATABASE_URL", "DATABASE_USER", "DATABASE_PASSWORD")
        assertEquals(required, problems.map { it.substringBefore(' ') })
    }

    @Test
    fun `load treats a blank value as missing`() {
        val problems = problems(valid + ("DISCORD_TOKEN" to "   "))

        assertEquals(1, problems.size)
        assertTrue(problems.single().startsWith("DISCORD_TOKEN"))
    }

    @Test
    fun `load rejects invalid values by variable name`() {
        val cases = mapOf(
            "DISCORD_GUILD_ID" to listOf("abc", "0", "-5"),
            "HTTP_PORT" to listOf("0", "65536", "http"),
            "DATABASE_POOL_SIZE" to listOf("0", "51", "many"),
            "DATABASE_SOCKET_TIMEOUT_SECONDS" to listOf("0", "3601", "-1", "soon"),
            "DATABASE_URL" to listOf("jdbc:mysql://db/bot", "db:5432/bot"),
            "AUDIT_RETENTION_DAYS" to listOf("0", "29", "3651", "-30", "forever", "30.5"),
            "RECONCILE_INTERVAL_MINUTES" to listOf("0", "4", "1441", "-5", "hourly", "5.5"),
            "CUSTOMER_ROLE_ID" to listOf("0", "-1", "role", "12.5"),
        )
        for ((name, values) in cases) {
            for (value in values) {
                val problems = problems(valid + (name to value))
                assertEquals(listOf(name), problems.map { it.substringBefore(' ') }, "$name=$value")
            }
        }
    }

    @Test
    fun `load collects invalid values together with missing ones`() {
        val problems = problems(mapOf("DISCORD_GUILD_ID" to "abc", "HTTP_PORT" to "0"))

        val names = problems.map { it.substringBefore(' ') }
        assertTrue(names.containsAll(listOf("DISCORD_TOKEN", "DISCORD_GUILD_ID", "HTTP_PORT", "DATABASE_URL")))
    }

    @Test
    fun `load error never contains a variable value`() {
        val env = valid + mapOf(
            "DISCORD_GUILD_ID" to "guild-sentinel-3",
            "HTTP_PORT" to "port-sentinel-4",
            "DATABASE_URL" to "jdbc:postgresql://user:url-sentinel-5@db/bot",
        )

        val message = assertFailsWith<ConfigException> { EnvConfig.load(env) }.message.orEmpty()

        for (sentinel in listOf("token-sentinel-1", "password-sentinel-2", "guild-sentinel-3", "port-sentinel-4", "url-sentinel-5")) {
            assertFalse(sentinel in message, sentinel)
        }
    }

    @Test
    fun `load rejects a DATABASE_URL carrying credentials`() {
        val urls = listOf(
            "jdbc:postgresql://bot:secret@db:5432/bot",
            "jdbc:postgresql://db:5432/bot?password=secret",
            "jdbc:postgresql://db:5432/bot?ssl=true&PASSWORD=secret",
            "jdbc:postgresql://db:5432/bot?user=bot",
            "jdbc:postgresql://db:5432/bot?sslmode=require&sslpassword=secret",
        )
        for (url in urls) {
            val problems = problems(valid + ("DATABASE_URL" to url))
            assertEquals(listOf("DATABASE_URL"), problems.map { it.substringBefore(' ') }, url)
        }
    }

    @Test
    fun `load rejects a socketTimeout in the DATABASE_URL because it would override the configured one`() {
        for (url in listOf("jdbc:postgresql://db/bot?socketTimeout=0", "jdbc:postgresql://db/bot?ssl=true&SOCKETTIMEOUT=5")) {
            val problems = problems(valid + ("DATABASE_URL" to url))

            assertEquals(listOf("DATABASE_URL"), problems.map { it.substringBefore(' ') }, url)
            assertTrue("DATABASE_SOCKET_TIMEOUT_SECONDS" in problems.single(), url)
        }
    }

    @Test
    fun `load accepts a DATABASE_URL with harmless parameters`() {
        val config = EnvConfig.load(valid + ("DATABASE_URL" to "jdbc:postgresql://db:5432/bot?sslmode=require"))

        assertEquals("jdbc:postgresql://db:5432/bot?sslmode=require", config.databaseUrl)
    }

    @Test
    fun `an empty or blank LOG_LEVEL falls back to the default`() {
        for (raw in listOf("", "   ")) {
            assertEquals(LogLevel.INFO, EnvConfig.load(valid + ("LOG_LEVEL" to raw)).logLevel, "[$raw]")
        }
        assertEquals(LogLevel.INFO, EnvConfig.load(valid).logLevel)
    }

    @Test
    fun `LOG_LEVEL accepts a level in any case`() {
        assertEquals(LogLevel.DEBUG, EnvConfig.load(valid + ("LOG_LEVEL" to "debug")).logLevel)
        assertEquals(LogLevel.WARN, EnvConfig.load(valid + ("LOG_LEVEL" to " Warn ")).logLevel)
    }

    @Test
    fun `an invalid LOG_LEVEL fails the start naming the variable and the choices`() {
        val problem = problems(valid + ("LOG_LEVEL" to "verbose-sentinel-6")).single()

        assertTrue(problem.startsWith("LOG_LEVEL must be one of TRACE, DEBUG, INFO, WARN, ERROR"), problem)
        assertFalse("verbose-sentinel-6" in problem)
    }

    @Test
    fun `audit retention is unset by default and accepts the boundaries`() {
        assertNull(EnvConfig.load(valid).auditRetentionDays)
        assertNull(EnvConfig.load(valid + ("AUDIT_RETENTION_DAYS" to "  ")).auditRetentionDays)
        assertEquals(30, EnvConfig.load(valid + ("AUDIT_RETENTION_DAYS" to "30")).auditRetentionDays)
        assertEquals(3650, EnvConfig.load(valid + ("AUDIT_RETENTION_DAYS" to " 3650 ")).auditRetentionDays)
    }

    @Test
    fun `reconcile interval defaults to an hour and accepts the boundaries`() {
        assertEquals(60, EnvConfig.load(valid).reconcileIntervalMinutes)
        assertEquals(60, EnvConfig.load(valid + ("RECONCILE_INTERVAL_MINUTES" to " ")).reconcileIntervalMinutes)
        assertEquals(5, EnvConfig.load(valid + ("RECONCILE_INTERVAL_MINUTES" to "5")).reconcileIntervalMinutes)
        assertEquals(1440, EnvConfig.load(valid + ("RECONCILE_INTERVAL_MINUTES" to " 1440 ")).reconcileIntervalMinutes)
    }

    @Test
    fun `customer role is optional and a positive id`() {
        assertNull(EnvConfig.load(valid).customerRoleId)
        assertNull(EnvConfig.load(valid + ("CUSTOMER_ROLE_ID" to "  ")).customerRoleId)
        assertEquals(123456789012345678L, EnvConfig.load(valid + ("CUSTOMER_ROLE_ID" to " 123456789012345678 ")).customerRoleId)
    }

    @Test
    fun `toString redacts the token and the password`() {
        val text = EnvConfig.load(valid).toString()

        assertFalse("token-sentinel-1" in text)
        assertFalse("password-sentinel-2" in text)
    }

    private val migration = valid + mapOf(
        "DATABASE_MIGRATION_USER" to "bot_owner",
        "DATABASE_MIGRATION_PASSWORD" to "migration-sentinel-3",
    )

    @Test
    fun `the migration pair is optional and read as a pair`() {
        val none = EnvConfig.load(valid)
        assertNull(none.migrationUser)
        assertNull(none.migrationPassword)
        assertNull(EnvConfig.load(valid + ("DATABASE_MIGRATION_USER" to " ") + ("DATABASE_MIGRATION_PASSWORD" to "")).migrationUser)

        val pair = EnvConfig.load(migration)
        assertEquals("bot_owner", pair.migrationUser)
        assertEquals("migration-sentinel-3", pair.migrationPassword)
    }

    @Test
    fun `one half of the migration pair names the missing variable`() {
        assertEquals(
            listOf("DATABASE_MIGRATION_PASSWORD"),
            problems(valid + ("DATABASE_MIGRATION_USER" to "bot_owner")).map { it.substringBefore(' ') },
        )
        assertEquals(
            listOf("DATABASE_MIGRATION_USER"),
            problems(valid + ("DATABASE_MIGRATION_PASSWORD" to "migration-sentinel-3")).map { it.substringBefore(' ') },
        )
    }

    @Test
    fun `the migration user must differ from the app user and the app user must be a plain role name`() {
        assertEquals(listOf("DATABASE_MIGRATION_USER"), problems(migration + ("DATABASE_MIGRATION_USER" to "bot")).map { it.substringBefore(' ') })
        for (name in listOf("bot-app", "1bot", "bot\"; DROP", "a".repeat(64))) {
            val found = problems(migration + ("DATABASE_USER" to name))
            assertEquals(listOf("DATABASE_USER"), found.map { it.substringBefore(' ') }, name)
        }
        assertEquals("bot_app", EnvConfig.load(migration + ("DATABASE_USER" to "bot_app")).databaseUser)
    }

    @Test
    fun `migration credentials stay out of problems and toString`() {
        val text = EnvConfig.load(migration).toString()
        assertFalse("migration-sentinel-3" in text)
        assertTrue("bot_owner" in text)

        val found = problems(migration + ("DATABASE_USER" to "bad name")).joinToString()
        assertFalse("migration-sentinel-3" in found)
        assertFalse("password-sentinel-2" in found)
    }
}
