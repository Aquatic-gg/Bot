package gg.aquatic.bot.ticket

import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.subuser.SubuserStatus
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@Tag("integration")
class SupportPriorityIT {
    private val fixtures = TicketFixtures()
    private val store = fixtures.store()
    private val crates = fixtures.product("crates")
    private val other = fixtures.product("other")
    private val holder = 500L
    private val subuser = 501L
    private val stranger = 502L

    private fun rank(user: Long, product: Long = crates): PriorityResult = runBlocking {
        val ticket = assertIs<OpenResult.Opened>(store.open(fixtures.newTicket(user, product))).ticket
        PriorityResult(ticket.priority, ticket.licenseInactive)
    }

    private fun license(holder: Long, product: Long = crates, expiresIn: Duration? = null): Long = runBlocking {
        val expiry = expiresIn?.let { fixtures.clock.instant().plus(it) }
        fixtures.audited.write(fixtures.staff, fixtures.reason) {
            fixtures.licenses.create(it, product, holder, LicenseSource.MANUAL, expiry)
        }.id
    }

    @Test
    fun `a holder of a granting license of the product is a buyer`() {
        license(holder)

        assertEquals(PriorityResult(TicketPriority.BUYER, licenseInactive = false), rank(holder))
    }

    @Test
    fun `a subuser the license is shared with is a buyer`() {
        val shared = license(holder)
        fixtures.access.subuser(shared, subuser)

        assertEquals(PriorityResult(TicketPriority.BUYER, licenseInactive = false), rank(subuser))
        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = false), rank(subuser, other))
        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = false), rank(stranger))
    }

    @Test
    fun `pending and ended shares do not raise ticket priority`() {
        val shared = license(holder)
        fixtures.access.subuser(shared, subuser, SubuserStatus.PENDING)
        fixtures.access.subuser(shared, stranger, SubuserStatus.ENDED)

        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = false), rank(subuser))
        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = false), rank(stranger))
    }

    @Test
    fun `holder and subuser priority expire exactly at the product grace deadline`() {
        val product = fixtures.access.product("waves", grace = 2)
        val shared = license(holder, product, Duration.ofHours(1))
        fixtures.access.subuser(shared, subuser)

        fixtures.clock.advance(Duration.ofHours(3).minusSeconds(1))
        assertEquals(PriorityResult(TicketPriority.BUYER, licenseInactive = false), rank(holder, product))
        assertEquals(PriorityResult(TicketPriority.BUYER, licenseInactive = false), rank(subuser, product))

        fixtures.clock.advance(Duration.ofSeconds(1))
        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = true), rank(holder, product))
        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = true), rank(subuser, product))
    }

    @Test
    fun `staff suspension prevents shared buyer priority during grace`() = runBlocking {
        val product = fixtures.access.product("waves", grace = 2)
        val shared = license(holder, product, Duration.ofHours(1))
        fixtures.access.subuser(shared, subuser)
        fixtures.audited.write(fixtures.staff, fixtures.reason) { fixtures.licenses.setStaffSuspended(it, shared, true) }
        fixtures.clock.advance(Duration.ofHours(1))

        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = true), rank(subuser, product))
    }

    @Test
    fun `an expired license ranks normal and marks the ticket inactive`() {
        license(holder, expiresIn = Duration.ofDays(1))
        fixtures.clock.advance(Duration.ofDays(2))

        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = true), rank(holder))
    }

    @Test
    fun `a revoked or suspended license ranks normal and inactive`() = runBlocking {
        val revoked = license(holder)
        fixtures.audited.write(fixtures.staff, fixtures.reason) { fixtures.licenses.setStatus(it, revoked, LicenseStatus.REVOKED) }

        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = true), rank(holder))
    }

    @Test
    fun `a license of another product does not make a buyer of this one`() {
        license(holder, product = other)

        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = false), rank(holder, crates))
        assertEquals(PriorityResult(TicketPriority.BUYER, licenseInactive = false), rank(holder, other))
    }

    @Test
    fun `a granting license wins over an expired one of the same product`() {
        license(holder, expiresIn = Duration.ofDays(1))
        license(holder)
        fixtures.clock.advance(Duration.ofDays(2))

        assertEquals(PriorityResult(TicketPriority.BUYER, licenseInactive = false), rank(holder))
    }

    @Test
    fun `a user without any license is normal and not marked`() {
        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = false), rank(stranger))
    }
}
