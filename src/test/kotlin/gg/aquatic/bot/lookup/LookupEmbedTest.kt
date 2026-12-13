package gg.aquatic.bot.lookup

import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.ticket.TicketPriority
import gg.aquatic.bot.ticket.TicketStatus
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.utils.TimeFormat
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LookupEmbedTest {
    private val product = UserProfile.ProductRef(id = 7, slug = "crates", name = "Aquatic Crates")
    private val since = Instant.parse("2026-03-04T00:00:00Z")
    private val expiry = Instant.parse("2027-01-02T00:00:00Z")

    private fun profile(
        licenses: List<UserProfile.Held> = emptyList(),
        shared: List<UserProfile.Grant> = emptyList(),
        received: List<UserProfile.Grant> = emptyList(),
        punishments: List<UserProfile.Punished> = emptyList(),
        tickets: List<UserProfile.Opened> = emptyList(),
    ) = UserProfile(userId = 111, licenses, shared, received, punishments, tickets)

    private fun held(id: Long, expiresAt: Instant? = expiry) = UserProfile.Held(
        id, product, LicenseSource.MANUAL, LicenseStatus.ACTIVE, staffSuspended = false, expiresAt = expiresAt, granting = true,
    )

    private fun grant(id: Long, member: Long) = UserProfile.Grant(id, product, member, SubuserStatus.ACTIVE, since)

    private fun punished(id: Long, scope: UserProfile.ProductRef?) =
        UserProfile.Punished(id, PunishmentType.WARN, scope, since, expiresAt = null)

    private fun opened(id: Long, threadId: Long?) = UserProfile.Opened(
        id, product, TicketStatus.OPEN, TicketPriority.NORMAL, since, closedAt = null, threadId = threadId,
    )

    private fun MessageEmbed.value(namePrefix: String): String =
        assertNotNull(fields.firstOrNull { it.name!!.startsWith(namePrefix) }, "field $namePrefix").value!!

    @Test
    fun `a license shows its expiry and one without expiry says never`() {
        val embed = LookupEmbed.of(profile(licenses = listOf(held(1), held(2, expiresAt = null))))

        val lines = embed.value("Licenses").lines()

        assertTrue(lines[0].contains(TimeFormat.DATE_SHORT.format(expiry)), lines[0])
        assertTrue(lines[1].contains("never expires"), lines[1])
    }

    @Test
    fun `grants given and received both appear with the other member`() {
        val embed = LookupEmbed.of(profile(shared = listOf(grant(1, 222)), received = listOf(grant(2, 333))))

        assertTrue(embed.value("Subusers on their licenses").contains("<@222>"))
        assertTrue(embed.value("Subuser of").contains("<@333>"))
        assertTrue(!embed.value("Subusers on their licenses").contains("<@333>"))
    }

    @Test
    fun `a punishment over every product says all products`() {
        val embed = LookupEmbed.of(profile(punishments = listOf(punished(5, null), punished(6, product))))

        val lines = embed.value("Active punishments").lines()

        assertTrue(lines[0].contains("all products"), lines[0])
        assertTrue(lines[0].contains("permanent"), lines[0])
        assertTrue(lines[1].contains("`crates`"), lines[1])
    }

    @Test
    fun `a ticket links its thread and one without a thread says so`() {
        val embed = LookupEmbed.of(profile(tickets = listOf(opened(1, 555), opened(2, null))))

        val lines = embed.value("Recent tickets").lines()

        assertTrue(lines[0].contains("<#555>"), lines[0])
        assertTrue(lines[1].contains("no thread"), lines[1])
    }

    @Test
    fun `a product without a slug is shown by its id and its name never appears`() {
        val bare = UserProfile.ProductRef(id = 9, slug = "", name = "@everyone **Evil**")
        val embed = LookupEmbed.of(profile(licenses = listOf(held(1).copy(product = bare))))

        val line = embed.value("Licenses")

        assertTrue(line.contains("#9"), line)
        assertTrue(!line.contains("Evil"), line)
    }

    @Test
    fun `a profile with 60 licenses, 50 grants each way, 40 punishments and 10 tickets builds within Discord's limits and counts what it left out`() {
        val embed = LookupEmbed.of(
            profile(
                licenses = (1L..60).map { held(it) },
                shared = (1L..50).map { grant(it, 1_000_000_000_000_000L + it) },
                received = (1L..50).map { grant(it, 1_000_000_000_000_000L + it) },
                punishments = (1L..40).map { punished(it, product) },
                tickets = (1L..10).map { opened(it, 1_000_000_000_000_000L + it) },
            ),
        )

        assertTrue(embed.length <= MessageEmbed.EMBED_MAX_LENGTH_BOT, "embed length ${embed.length}")
        assertTrue(embed.fields.all { it.value!!.length <= MessageEmbed.VALUE_MAX_LENGTH })
        assertSection(embed, "Licenses", total = 60)
        assertSection(embed, "Subusers on their licenses", total = 50)
        assertSection(embed, "Subuser of", total = 50)
        assertSection(embed, "Active punishments", total = 40)
        assertSection(embed, "Recent tickets", total = 10)
    }

    private fun assertSection(embed: MessageEmbed, namePrefix: String, total: Int) {
        val lines = embed.value(namePrefix).lines()
        val shown = lines.count { it.startsWith("#") }
        val more = lines.lastOrNull { it.startsWith("… and ") }
        if (shown == total) {
            assertEquals(null, more, namePrefix)
        } else {
            assertTrue(shown < total, namePrefix)
            assertEquals("… and ${total - shown} more", more, namePrefix)
        }
    }

    @Test
    fun `an empty profile builds with None in every data section`() {
        val embed = LookupEmbed.of(profile())

        listOf("Licenses", "Subusers on their licenses", "Subuser of", "Active punishments", "Recent tickets").forEach {
            assertEquals("None", embed.value(it), it)
        }
    }

    @Test
    fun `the audit field names the audit commands for the member and their licenses`() {
        val embed = LookupEmbed.of(profile(licenses = listOf(held(41), held(42))))

        val audit = embed.value("Audit")

        assertTrue(audit.contains("/audit user"), audit)
        assertTrue(audit.contains("<@111>"), audit)
        assertTrue(audit.contains("/audit license"), audit)
        assertTrue(audit.contains("41, 42"), audit)
    }
}
