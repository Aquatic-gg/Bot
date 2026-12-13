package gg.aquatic.bot.ticket

import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.reconcile.SubuserGrant
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

@Tag("integration")
class SupportPriorityIT {
    private val fixtures = TicketFixtures()
    private val crates = fixtures.product("crates")
    private val other = fixtures.product("other")
    private val holder = 500L
    private val subuser = 501L
    private val stranger = 502L

    private fun rank(user: Long, product: Long = crates): PriorityResult = runBlocking {
        fixtures.database.transaction { fixtures.priority.of(this, user, product, fixtures.clock.instant()) }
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
        fixtures.grants += SubuserGrant(shared, subuser)

        assertEquals(PriorityResult(TicketPriority.BUYER, licenseInactive = false), rank(subuser))
        assertEquals(PriorityResult(TicketPriority.NORMAL, licenseInactive = false), rank(stranger))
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
