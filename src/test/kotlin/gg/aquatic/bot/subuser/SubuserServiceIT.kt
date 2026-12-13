package gg.aquatic.bot.subuser

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.AccessPolicy
import gg.aquatic.bot.license.LicenseCascade
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseResult
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.punishment.BlacklistLookup
import gg.aquatic.bot.testkit.FakeButtonMessages
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class SubuserServiceIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val invitations = FakeButtonMessages()
    private val blacklisted = mutableSetOf<Long>()
    private val holder = 1000L
    private val first = 2000L
    private val second = 3000L
    private val third = 4000L
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("tests"))
    private val service = SubuserService(
        fixture.database,
        fixture.audited,
        fixture.licenses,
        fixture.policies,
        fixture.grants,
        BlacklistLookup { user, _ -> user in blacklisted },
        invitations,
        fixture.dms,
        ReconcileTrigger { fixture.reconciled += it },
        clock,
    )

    private fun productWithSubusers(limit: Int = 2, swapLimit: Int = 3, grace: Int = 0): Long {
        val product = fixture.product(grace = grace)
        runBlocking {
            fixture.audited.write(staff, reason) {
                fixture.policies.set(it, product, AccessPolicy(graceHours = grace, subuserRoleId = SUBUSER_ROLE, subuserLimit = limit, swapLimit = swapLimit))
            }
        }
        return product
    }

    private fun invite(product: Long, by: Long = holder, user: Long) = runBlocking { service.invite(by, product, user) }

    private fun accept(grantId: Long, user: Long) = runBlocking { service.accept(grantId, user) }

    private fun remove(product: Long, user: Long) = runBlocking { service.remove(holder, product, user) }

    private fun grantId(invited: InviteResult) = assertIs<InviteResult.Invited>(invited).grantId

    private fun accessible(): Set<Long> = runBlocking { fixture.database.transaction { fixture.grants.all().map { it.userId }.toSet() } }

    private fun actions(licenseId: Long): List<String> =
        runBlocking { AuditLog(fixture.database).history(AuditTarget(AuditTargetKind.LICENSE, licenseId)) }.map { it.action.value }

    @Test
    fun `an invitation sends the buttons, grants nothing, and accepting activates it and tells the holder`() {
        val product = productWithSubusers()
        val license = fixture.license(product, holder, null)

        val id = grantId(invite(product, user = first))

        val sent = invitations.to(first).single()
        assertEquals(listOf(SubuserButtonIds.accept(id), SubuserButtonIds.decline(id)), sent.buttons.map { it.customId })
        assertEquals(emptySet(), accessible())
        assertEquals(mapOf(first to "PENDING"), fixture.grantStatuses(license.id))

        assertEquals(InvitationAnswer.Accepted("Crates"), accept(id, first))

        assertEquals(setOf(first), accessible())
        assertTrue(first in fixture.reconciled)
        assertEquals(1, fixture.dms.to(holder).size)
        assertEquals(setOf("subuser.invite", "subuser.accept"), actions(license.id).filter { it.startsWith("subuser.") }.toSet())
    }

    @Test
    fun `an invitation whose message timed out stays open and can still be accepted, any other failure ends it`() {
        val product = productWithSubusers()
        val license = fixture.license(product, holder, null)
        invitations.results[first] = DirectMessageResult.Failed("Discord did not answer within 10s", timedOut = true)
        invitations.results[second] = DirectMessageResult.Failed("Discord answered UNKNOWN_USER (10013)")

        val late = assertIs<InviteResult.DeliveryUnconfirmed>(invite(product, user = first))
        assertIs<InviteResult.Undeliverable>(invite(product, user = second))

        assertEquals(mapOf(first to "PENDING", second to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(InvitationAnswer.Accepted("Crates"), accept(late.grantId, first))
    }

    @Test
    fun `only the invited member can answer, and an answered invitation is gone`() {
        val product = productWithSubusers()
        fixture.license(product, holder, null)
        val id = grantId(invite(product, user = first))

        assertEquals(InvitationAnswer.Unavailable, accept(id, second))
        assertEquals(InvitationAnswer.Unavailable, accept(999_999L, first))
        assertEquals(emptySet(), accessible())

        assertEquals(InvitationAnswer.Accepted("Crates"), accept(id, first))
        assertEquals(InvitationAnswer.Unavailable, accept(id, first))
        assertEquals(InvitationAnswer.Unavailable, runBlocking { service.decline(id, first) })
        assertEquals(setOf(first), accessible())
    }

    @Test
    fun `declining ends the invitation and tells the holder, and the member can be invited again`() {
        val product = productWithSubusers()
        val license = fixture.license(product, holder, null)
        val id = grantId(invite(product, user = first))

        assertEquals(InvitationAnswer.Declined("Crates"), runBlocking { service.decline(id, first) })

        assertEquals(mapOf(first to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(1, fixture.dms.to(holder).size)
        assertIs<InviteResult.Invited>(invite(product, user = first))
    }

    @Test
    fun `the subuser limit counts invitations and active grants`() {
        val product = productWithSubusers(limit = 2)
        fixture.license(product, holder, null)
        grantId(invite(product, user = first))
        val secondId = grantId(invite(product, user = second))
        accept(secondId, second)

        assertEquals(InviteResult.LimitReached(2), invite(product, user = third))
        assertEquals(RemoveResult.Removed(hadAccess = true), remove(product, second))
        assertIs<InviteResult.Invited>(invite(product, user = third))
    }

    @Test
    fun `a subuser cannot add subusers, and neither can a member without a license`() {
        val product = productWithSubusers()
        fixture.license(product, holder, null)
        accept(grantId(invite(product, user = first)), first)

        assertEquals(InviteResult.NotHolder, invite(product, by = first, user = second))
        assertEquals(InviteResult.NotHolder, invite(product, by = 5555L, user = second))
        assertEquals(InviteResult.SelfInvite, invite(product, user = holder))
    }

    @Test
    fun `a product without a subuser policy cannot be shared`() {
        val product = fixture.product()
        fixture.license(product, holder, null)

        assertEquals(InviteResult.Disabled, invite(product, user = first))
        assertEquals(emptyList(), invitations.attempts.toList())
    }

    @Test
    fun `a holder, an existing invitation, an existing subuser and a blacklisted member are refused`() {
        val product = productWithSubusers(limit = 5)
        fixture.license(product, holder, null)
        fixture.license(product, second, null)
        accept(grantId(invite(product, user = first)), first)
        val pending = invite(product, user = third)
        assertIs<InviteResult.Invited>(pending)

        assertEquals(InviteResult.InviteeIsHolder, invite(product, user = second))
        assertEquals(InviteResult.AlreadySubuser, invite(product, user = first))
        assertEquals(InviteResult.AlreadyInvited, invite(product, user = third))
        blacklisted += 6000L
        assertEquals(InviteResult.InviteeBlocked, invite(product, user = 6000L))
    }

    @Test
    fun `a blacklist that lands between invite and accept stops the accept`() {
        val product = productWithSubusers()
        fixture.license(product, holder, null)
        val id = grantId(invite(product, user = first))

        blacklisted += first

        assertEquals(InvitationAnswer.Blocked, accept(id, first))
        assertEquals(emptySet(), accessible())
    }

    @Test
    fun `an invitation expires after seven days and the member can be invited again`() {
        val product = productWithSubusers(limit = 1)
        val license = fixture.license(product, holder, null)
        val id = grantId(invite(product, user = first))

        clock.advance(Duration.ofDays(7).plusSeconds(1))

        assertEquals(InvitationAnswer.Expired, accept(id, first))
        assertEquals(mapOf(first to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(emptySet(), accessible())

        val stale = grantId(invite(product, user = second))
        clock.advance(Duration.ofDays(8))
        // The stale invitation does not take the only place, and inviting the same member again replaces it.
        assertIs<InviteResult.Invited>(invite(product, user = second))
        assertEquals(1, runBlocking { service.overview(holder) }.shared.size)
        assertEquals(InvitationAnswer.Unavailable, accept(stale, second))
    }

    @Test
    fun `a member whose private messages are closed ends the invitation and the holder is told`() {
        val product = productWithSubusers()
        val license = fixture.license(product, holder, null)
        invitations.results[first] = DirectMessageResult.Closed

        assertEquals(InviteResult.Undeliverable("Crates"), invite(product, user = first))

        assertEquals(mapOf(first to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(emptySet(), accessible())
    }

    @Test
    fun `removals are limited to three per thirty days and the window moves with the clock`() {
        val product = productWithSubusers(limit = 5)
        fixture.license(product, holder, null)
        val members = listOf(2001L, 2002L, 2003L, 2004L)
        members.forEach { accept(grantId(invite(product, user = it)), it) }

        members.take(3).forEach { assertEquals(RemoveResult.Removed(hadAccess = true), remove(product, it)) }
        assertEquals(RemoveResult.QuotaReached(3, 30), remove(product, members[3]))
        assertEquals(setOf(members[3]), accessible())

        clock.advance(Duration.ofDays(31))

        assertEquals(RemoveResult.Removed(hadAccess = true), remove(product, members[3]))
    }

    @Test
    fun `withdrawing an invitation that was never accepted is free and removing a stranger is refused`() {
        val product = productWithSubusers(swapLimit = 0)
        fixture.license(product, holder, null)
        invite(product, user = first)

        assertEquals(RemoveResult.Removed(hadAccess = false), remove(product, first))
        assertEquals(RemoveResult.NotSubuser, remove(product, second))
    }

    @Test
    fun `a system end of a grant does not count against the removal quota`() {
        val product = productWithSubusers(limit = 5, swapLimit = 1)
        val license = fixture.license(product, holder, null)
        accept(grantId(invite(product, user = first)), first)
        accept(grantId(invite(product, user = second)), second)
        runBlocking {
            fixture.audited.write(Actor.System("tests"), reason) { scope -> fixture.grants.endAll(scope, license.id, SubuserEndKind.LICENSE_ENDED) }
        }
        accept(grantId(invite(product, user = third)), third)

        assertEquals(RemoveResult.Removed(hadAccess = true), remove(product, third))
    }

    @Test
    fun `staff removal ignores the holder's exhausted quota, is audited under the staff member and tells the subuser`() {
        val product = productWithSubusers(limit = 5, swapLimit = 1)
        val license = fixture.license(product, holder, null)
        accept(grantId(invite(product, user = first)), first)
        accept(grantId(invite(product, user = second)), second)
        assertEquals(RemoveResult.Removed(hadAccess = true), remove(product, first))
        assertEquals(RemoveResult.QuotaReached(1, 30), remove(product, second))
        val staffReason = checkNotNull(Reason.parse("subuser sold the access"))

        val result = runBlocking { service.removeAsStaff(staff, staffReason, holder, product, second) }

        assertEquals(StaffRemoveResult.Removed(hadAccess = true), result)
        assertEquals(mapOf(first to "ENDED", second to "ENDED"), fixture.grantStatuses(license.id))
        val entry = runBlocking { AuditLog(fixture.database).history(AuditTarget(AuditTargetKind.LICENSE, license.id)) }
            .last { it.action.value == "subuser.end" }
        assertEquals(staff, entry.actor)
        assertEquals(staffReason.text, entry.reason)
        assertTrue(second in fixture.reconciled)
        assertEquals(listOf("Your shared access to Crates was removed by staff."), fixture.dms.to(second))
    }

    @Test
    fun `staff withdrawing an invitation tells nobody, a stranger is refused and staff cannot act on their own license`() {
        val product = productWithSubusers()
        val license = fixture.license(product, holder, null)
        invite(product, user = first)

        assertEquals(StaffRemoveResult.Removed(hadAccess = false), runBlocking { service.removeAsStaff(staff, reason, holder, product, first) })
        assertEquals(emptyList(), fixture.dms.to(first))
        assertEquals(StaffRemoveResult.NotSubuser, runBlocking { service.removeAsStaff(staff, reason, holder, product, second) })
        assertEquals(StaffRemoveResult.NotSubuser, runBlocking { service.removeAsStaff(staff, reason, 5555L, product, first) })

        val own = Actor.Staff(holder)
        accept(grantId(invite(product, user = second)), second)
        assertEquals(StaffRemoveResult.OwnLicense, runBlocking { service.removeAsStaff(own, reason, holder, product, second) })
        assertEquals(mapOf(first to "ENDED", second to "ACTIVE"), fixture.grantStatuses(license.id))
    }

    @Test
    fun `an expiring license ends every grant, invitations included, and tells the members who had access`() {
        val product = productWithSubusers()
        val license = fixture.license(product, holder, clock.instant().plus(Duration.ofDays(1)))
        accept(grantId(invite(product, user = first)), first)
        val pending = grantId(invite(product, user = second))

        clock.advance(Duration.ofDays(2))
        runBlocking { fixture.sweep().run() }

        assertEquals(mapOf(first to "ENDED", second to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(emptySet(), accessible())
        assertEquals(1, fixture.dms.to(first).size)
        assertEquals(InvitationAnswer.Unavailable, accept(pending, second))
        assertTrue(first in fixture.reconciled)
    }

    @Test
    fun `a revoked license ends every grant, invitations included, and tells the members who had access`() {
        val product = productWithSubusers()
        val license = fixture.license(product, holder, null)
        accept(grantId(invite(product, user = first)), first)
        invite(product, user = second)
        val licenses = LicenseService(
            fixture.audited,
            fixture.licenses,
            fixture.policies,
            LicenseCascade(fixture.grants, fixture.policies, fixture.dms, ReconcileTrigger { fixture.reconciled += it }, LicenseInactiveListener.None, clock),
            clock,
        )

        assertIs<LicenseResult.Revoked>(runBlocking { licenses.revoke(staff, reason, product, holder) })

        assertEquals(mapOf(first to "ENDED", second to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(emptySet(), accessible())
        assertEquals(1, fixture.dms.to(first).size)
        assertEquals(emptyList(), fixture.dms.to(second))
    }

    @Test
    fun `the overview lists what a member shares and what is shared with them`() {
        val product = productWithSubusers()
        fixture.license(product, holder, null)
        accept(grantId(invite(product, user = first)), first)
        invite(product, user = second)

        val mine = runBlocking { service.overview(holder) }
        val theirs = runBlocking { service.overview(first) }

        assertEquals(setOf(first to SubuserStatus.ACTIVE, second to SubuserStatus.PENDING), mine.shared.map { it.subuserId to it.status }.toSet())
        assertEquals(emptyList(), mine.received)
        assertEquals(listOf(holder), theirs.received.map { it.holderId })
        assertEquals(emptyList(), theirs.shared)
    }

    private companion object {
        const val SUBUSER_ROLE = 9001L
    }
}
