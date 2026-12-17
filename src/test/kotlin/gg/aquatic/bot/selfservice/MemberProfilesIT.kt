package gg.aquatic.bot.selfservice

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.PunishmentType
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
    private val punishments = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger.None, fixture.dms, LicenseInactiveListener.None),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        fixture.clock,
    )
    private val profiles = MemberProfiles(fixture.database, fixture.policies, fixture.clock, punishments)
    private val member = 123456789012345L
    private val other = 987654321098765L

    private suspend fun suspendAccess(user: Long, product: Long?) {
        val request = PunishmentRequest(user, PunishmentType.LICENSE_SUSPEND, product, Duration.ofHours(1))
        val reason = checkNotNull(Reason.parse("private reason"))
        assertIs<PunishResult.Created>(punishments.create(Actor.Staff(111L), reason, request))
    }

    @Test
    fun `holder product suspension affects both profiles until expiry without disclosing the cause`() = runBlocking {
        val product = fixture.product()
        val license = fixture.license(product, member, null)
        fixture.license(fixture.product("tags"), member, null)
        fixture.subuser(license.id, other)
        suspendAccess(member, product)
        val own = profiles.read(member)
        assertContains(own, "**crates** · Inactive")
        assertContains(own, "**tags** · Active")
        val shared = profiles.read(other)
        assertContains(shared, "Shared with you · crates · Inactive")
        assertFalse(member.toString() in shared || "suspend" in shared.lowercase() || "private reason" in shared)
        fixture.clock.advance(Duration.ofHours(1))
        assertContains(profiles.read(member), "**crates** · Active")
        assertContains(profiles.read(other), "Shared with you · crates · Active")
    }

    @Test
    fun `global recipient suspension blocks own and received products without blocking the holder`() = runBlocking {
        val license = fixture.license(fixture.product(), member, null)
        fixture.subuser(license.id, other)
        fixture.license(fixture.product("tags", grace = 2), other, fixture.clock.instant())
        suspendAccess(other, null)
        val recipient = profiles.read(other)
        assertContains(recipient, "**tags** · Inactive")
        assertContains(recipient, "Shared with you · crates · Inactive")
        assertContains(profiles.read(member), "**crates** · Active")
        fixture.clock.advance(Duration.ofHours(1))
        assertContains(profiles.read(other), "**tags** · Grace period")
    }

    @Test
    fun `tickets show only the callers reference and omit private attachments`() = runBlocking {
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
        val oldest = fixture.license(fixture.product("item0"), member, null)
        fixture.subuser(oldest.id, other)
        for (index in 1..10) fixture.license(fixture.product("item$index"), member, null)
        val text = profiles.read(member)
        assertContains(text, "newest 10 licenses")
        assertContains(text, "item10")
        assertContains(text, "none sent for the licenses above")
        assertFalse("No current shares" in text)
        assertFalse("item0" in text)
        assertTrue(text.length <= 4000)
    }
}
