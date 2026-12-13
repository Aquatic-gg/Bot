package gg.aquatic.bot.license

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

@Tag("integration")
class LicenseSyncIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val staff = Actor.Staff(111L)
    private val marketplace = Actor.System("marketplace-sync")
    private val reason = checkNotNull(Reason.parse("marketplace report"))
    private val holder = 1000L
    private val subuser = 2000L
    private val cascade = LicenseCascade(
        fixture.grants,
        fixture.policies,
        fixture.dms,
        ReconcileTrigger { fixture.reconciled += it },
        LicenseInactiveListener { licenseId, _, _ -> fixture.inactive += licenseId },
        clock,
    )
    private val service = LicenseService(fixture.audited, fixture.licenses, fixture.policies, cascade, clock)
    private val sync = LicenseSync(fixture.licenses, cascade)

    private fun report(licenseId: Long, status: LicenseStatus, expiry: Instant? = null): SyncResult = runBlocking {
        fixture.audited.write(marketplace, reason) { sync.apply(it, licenseId, status, expiry) }
    }

    private fun status(licenseId: Long): LicenseStatus = runBlocking {
        fixture.database.transaction {
            LicenseStatus.valueOf(LicenseTable.selectAll().where { LicenseTable.id eq licenseId }.single()[LicenseTable.status])
        }
    }

    @Test
    fun `a license staff revoked stays revoked when the marketplace reports it active`() {
        val product = fixture.product()
        val license = fixture.license(product, holder, null)
        runBlocking { service.revoke(staff, reason, product, holder) }

        assertEquals(SyncResult.Locked, report(license.id, LicenseStatus.ACTIVE, clock.instant().plus(Duration.ofDays(30))))

        assertEquals(LicenseStatus.REVOKED, status(license.id))
    }

    @Test
    fun `a report that matches the license, or names none, answers without a change`() {
        val license = fixture.license(fixture.product(), holder, null)

        assertEquals(SyncResult.NoChange, report(license.id, LicenseStatus.ACTIVE))
        assertEquals(SyncResult.Missing, report(99_999L, LicenseStatus.ACTIVE))
    }

    @Test
    fun `a report moves the expiry of an active license`() {
        val license = fixture.license(fixture.product(), holder, clock.instant().plus(Duration.ofDays(1)))
        val renewed = clock.instant().plus(Duration.ofDays(30))

        assertEquals(SyncResult.Applied, report(license.id, LicenseStatus.ACTIVE, renewed))

        assertEquals(renewed, runBlocking { fixture.licenses.licensesOf(holder) }.single().expiresAt)
        assertEquals(emptyList(), fixture.inactive)
    }

    @Test
    fun `a revoked or refunded report cascades like a staff revoke, once per license`() {
        val product = fixture.product()
        val license = fixture.license(product, holder, null)
        fixture.subuser(license.id, subuser)

        assertEquals(SyncResult.Applied, report(license.id, LicenseStatus.REFUNDED))

        assertEquals(LicenseStatus.REFUNDED, status(license.id))
        assertEquals(mapOf(subuser to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(1, fixture.dms.to(subuser).size)
        assertEquals(listOf(license.id), fixture.inactive)
        assertEquals(true, subuser in fixture.reconciled)

        assertEquals(SyncResult.NoChange, report(license.id, LicenseStatus.REFUNDED))
        assertEquals(SyncResult.Applied, report(license.id, LicenseStatus.REVOKED))
        assertEquals(listOf(license.id), fixture.inactive)
    }

    @Test
    fun `a marketplace revocation can be undone by a later active report, unlike a staff one`() {
        val license = fixture.license(fixture.product(), holder, null)
        report(license.id, LicenseStatus.REVOKED)

        assertEquals(SyncResult.Applied, report(license.id, LicenseStatus.ACTIVE))

        assertEquals(LicenseStatus.ACTIVE, status(license.id))
    }
}
