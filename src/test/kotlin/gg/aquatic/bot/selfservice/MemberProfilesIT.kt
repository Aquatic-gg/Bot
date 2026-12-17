package gg.aquatic.bot.selfservice

import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.ticket.NewTicket
import gg.aquatic.bot.ticket.OpenResult
import gg.aquatic.bot.ticket.SupportPriority
import gg.aquatic.bot.ticket.TicketStore
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class MemberProfilesIT {
    private val fixture = ExpiryFixture()
    private val profiles = MemberProfiles(fixture.database, fixture.policies, fixture.clock)
    private val member = 123456789012345L
    private val other = 987654321098765L

    @Test
    fun `tickets show only the callers reference and omit private attachments`() = runBlocking {
        val punishments = PunishmentStore(
            fixture.database,
            fixture.audited,
            PunishmentCascade(ReconcileTrigger.None, fixture.dms, LicenseInactiveListener.None),
            fixture.grants,
            fixture.licenses,
            fixture.policies,
            fixture.clock,
        )
        val priority = SupportPriority(fixture.licenses, fixture.grants, fixture.policies)
        val store = TicketStore(fixture.database, priority, punishments, 10, fixture.clock)
        val product = fixture.product()
        suspend fun open(user: Long): Long {
            val ticket = NewTicket(user, product, "1.21.4", "Paper", "4.2.0", "https://logs.example/secret")
            return assertIs<OpenResult.Opened>(store.open(ticket)).ticket.id
        }
        val mine = open(member)
        val theirs = open(other)
        val text = profiles.read(member)
        assertContains(text, "#$mine · crates")
        assertFalse("#$theirs ·" in text || "secret" in text)
    }

    @Test
    fun `private profile omits identities and unrelated products and respects invitation expiry`() = runBlocking {
        val own = fixture.license(fixture.product(), member, null)
        fixture.subuser(own.id, other)
        val theirs = fixture.license(fixture.product("tags"), other, null)
        fixture.subuser(theirs.id, member, SubuserStatus.PENDING)
        fixture.license(fixture.product("private"), other, null)

        val text = profiles.read(member)
        assertContains(text, "Shared by you · crates")
        assertContains(text, "Shared with you · tags · Invitation pending")
        assertFalse("private" in text || other.toString() in text || member.toString() in text)
        fixture.clock.advance(Duration.ofDays(7))
        assertFalse("tags" in profiles.read(member))
    }

    @Test
    fun `grace changes access until expiry and an erased profile matches a new member`() = runBlocking {
        val empty = profiles.read(member)
        assertContains(empty, "No licenses")
        fixture.license(fixture.product(grace = 1), member, fixture.clock.instant())
        assertContains(profiles.read(member), "Grace period")
        fixture.clock.advance(Duration.ofHours(1))
        assertContains(profiles.read(member), "Inactive · expired")
        val privacy = ErasureService(fixture.database, fixture.clock)
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(member), other, reviewed = true))
        assertEquals(empty, profiles.read(member))
    }

    @Test
    fun `large profiles show the newest licenses and signal truncation`() = runBlocking {
        repeat(13) { fixture.license(fixture.product("item$it"), member, null) }
        val text = profiles.read(member)
        assertContains(text, "newest 10 licenses")
        assertContains(text, "item12")
        assertFalse("item0" in text)
        assertTrue(text.length <= 4000)
    }
}
