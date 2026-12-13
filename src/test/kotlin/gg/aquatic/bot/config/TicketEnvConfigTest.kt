package gg.aquatic.bot.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TicketEnvConfigTest {
    private val base = mapOf(
        "DISCORD_TOKEN" to "token-sentinel-1",
        "DISCORD_GUILD_ID" to "123456789",
        "DATABASE_URL" to "jdbc:postgresql://db:5432/bot",
        "DATABASE_USER" to "bot",
        "DATABASE_PASSWORD" to "password-sentinel-2",
    )
    private val group = mapOf("TICKET_CHANNEL_ID" to "111", "TICKET_SUPPORT_ROLE_ID" to "222")
    private val valid = base + group

    private fun problems(env: Map<String, String>): List<String> =
        assertFailsWith<ConfigException> { EnvConfig.load(env) }.problems

    @Test
    fun `no ticket variable leaves tickets off`() {
        assertNull(EnvConfig.load(base).tickets)
    }

    @Test
    fun `the group alone loads with the documented defaults`() {
        val config = assertNotNull(EnvConfig.load(valid).tickets)

        assertEquals(111L, config.channelId)
        assertEquals(222L, config.supportRoleId)
        assertEquals(2, config.maxOpen)
        assertEquals(48, config.inactivityWarnHours)
        assertEquals(24, config.inactivityCloseHours)
        assertNull(config.transcriptRetentionDays)
    }

    @Test
    fun `a partly set group names exactly the missing variable`() {
        for (missing in group.keys) {
            assertEquals(listOf(missing), problems(valid - missing).map { it.substringBefore(' ') }, missing)
        }
    }

    @Test
    fun `a tuning variable without the group is a problem, not a silently disabled feature`() {
        val problems = problems(base + mapOf("TICKET_MAX_OPEN" to "3"))

        assertEquals(listOf("TICKET_CHANNEL_ID", "TICKET_SUPPORT_ROLE_ID"), problems.map { it.substringBefore(' ') })
    }

    @Test
    fun `values at both ends of every range load`() {
        val low = assertNotNull(
            EnvConfig.load(
                valid + mapOf(
                    "TICKET_MAX_OPEN" to "1",
                    "TICKET_INACTIVITY_WARN_HOURS" to "1",
                    "TICKET_INACTIVITY_CLOSE_HOURS" to "1",
                    "TICKET_TRANSCRIPT_RETENTION_DAYS" to "30",
                ),
            ).tickets,
        )
        val high = assertNotNull(
            EnvConfig.load(
                valid + mapOf(
                    "TICKET_MAX_OPEN" to "10",
                    "TICKET_INACTIVITY_WARN_HOURS" to "120",
                    "TICKET_INACTIVITY_CLOSE_HOURS" to "47",
                    "TICKET_TRANSCRIPT_RETENTION_DAYS" to "3650",
                ),
            ).tickets,
        )

        assertEquals(30, low.transcriptRetentionDays)
        assertEquals(10, high.maxOpen)
        assertEquals(167, high.inactivityWarnHours + high.inactivityCloseHours)
    }

    @Test
    fun `each variable one step outside its range is refused and named`() {
        val outside = mapOf(
            "TICKET_MAX_OPEN" to listOf("0", "11", "two"),
            "TICKET_INACTIVITY_WARN_HOURS" to listOf("0", "121"),
            "TICKET_INACTIVITY_CLOSE_HOURS" to listOf("0", "73"),
            "TICKET_TRANSCRIPT_RETENTION_DAYS" to listOf("29", "3651"),
            "TICKET_CHANNEL_ID" to listOf("0", "-1", "abc"),
            "TICKET_SUPPORT_ROLE_ID" to listOf("0", "abc"),
        )
        for ((name, values) in outside) {
            for (value in values) {
                val problems = problems(valid + (name to value))

                assertEquals(listOf(name), problems.map { it.substringBefore(' ') }, "$name=$value")
            }
        }
    }

    @Test
    fun `warning plus closing hours must stay under the week a private thread lives`() {
        val over = valid + mapOf("TICKET_INACTIVITY_WARN_HOURS" to "120", "TICKET_INACTIVITY_CLOSE_HOURS" to "48")

        val problems = problems(over)

        assertEquals(1, problems.size)
        assertTrue(problems.single().contains("168"))
    }

    @Test
    fun `a problem message and the config text never carry the configured ids or the secrets`() {
        val config = assertNotNull(EnvConfig.load(valid).tickets)
        val problems = problems(valid + ("TICKET_MAX_OPEN" to "99"))

        assertFalse(problems.any { "111" in it || "222" in it || "sentinel" in it })
        assertFalse(EnvConfig.load(valid).toString().contains("sentinel"))
        assertEquals(config, EnvConfig.load(valid).tickets)
    }
}
