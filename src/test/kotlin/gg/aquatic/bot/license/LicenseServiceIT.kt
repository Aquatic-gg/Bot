package gg.aquatic.bot.license

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditEntry
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.subuser.SubuserStatus
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class LicenseServiceIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val dms = fixture.dms
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("manual action for tests"))
    private val holder = 1000L
    private val subuser = 2000L
    private val service = LicenseService(
        fixture.audited,
        fixture.licenses,
        fixture.policies,
        LicenseCascade(
            fixture.grants,
            fixture.policies,
            dms,
            ReconcileTrigger { fixture.reconciled += it },
            LicenseInactiveListener { licenseId, _, _ -> fixture.inactive += licenseId },
            clock,
        ),
        clock,
    )

    private fun grant(product: Long, duration: Duration? = null) =
        runBlocking { service.grant(staff, reason, product, holder, duration) }

    private fun revoke(product: Long) = runBlocking { service.revoke(staff, reason, product, holder) }

    private fun extend(product: Long, duration: Duration) = runBlocking { service.extend(staff, reason, product, holder, duration) }

    private fun history(licenseId: Long): List<AuditEntry> =
        runBlocking { AuditLog(fixture.database).history(AuditTarget(AuditTargetKind.LICENSE, licenseId)) }

    private fun stored(licenseId: Long): License = runBlocking {
        fixture.database.transaction {
            LicenseTable.selectAll().where { LicenseTable.id eq licenseId }.single().let {
                License(
                    it[LicenseTable.id], it[LicenseTable.productId], checkNotNull(it[LicenseTable.holderDiscordId]),
                    LicenseSource.valueOf(it[LicenseTable.origin]), LicenseStatus.valueOf(it[LicenseTable.status]),
                    it[LicenseTable.expiresAt]?.toInstant(), it[LicenseTable.staffSuspended],
                )
            }
        }
    }

    @Test
    fun `a granted license with an expiry is ended by the sweep like a marketplace license`() {
        val product = fixture.product()
        val license = assertIs<LicenseResult.Granted>(grant(product, Duration.ofHours(2))).license
        assertEquals(LicenseSource.MANUAL, license.source)
        assertEquals(clock.instant().plus(Duration.ofHours(2)), license.expiresAt)
        fixture.subuser(license.id, subuser)

        clock.advance(Duration.ofHours(3))
        runBlocking { fixture.sweep().run() }

        assertEquals(listOf(license.id), fixture.inactive)
        assertEquals(mapOf(subuser to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(1, history(license.id).count { it.action.value == "license.create" && it.reason == reason.text })
    }

    @Test
    fun `a second grant while one gives access is refused, and a grant after it lapsed is not`() {
        val product = fixture.product()
        grant(product, Duration.ofDays(1))

        assertEquals(LicenseResult.AlreadyGranting, grant(product))

        clock.advance(Duration.ofDays(2))
        assertIs<LicenseResult.Granted>(grant(product))
    }

    @Test
    fun `a grant inside another write carries the given source and expiry and refuses a holder who already has access`() {
        val product = fixture.product()
        val expiresAt = clock.instant().plus(Duration.ofDays(5))
        val inWrite = { source: LicenseSource ->
            runBlocking {
                fixture.audited.write(staff, reason) { scope -> service.grantIn(scope, product, holder, source, expiresAt) }
            }
        }

        val granted = assertIs<LicenseResult.Granted>(inWrite(LicenseSource.BUILTBYBIT)).license

        assertEquals(LicenseSource.BUILTBYBIT, granted.source)
        assertEquals(expiresAt, granted.expiresAt)
        assertEquals(LicenseResult.AlreadyGranting, inWrite(LicenseSource.SPIGOTMC))
        assertEquals(listOf(granted), runBlocking { fixture.licenses.licensesOf(holder) })
    }

    @Test
    fun `a grant of an unknown product is refused and records nothing`() {
        assertEquals(LicenseResult.UnknownProduct, grant(99_999L))
        assertEquals(emptyList(), runBlocking { fixture.licenses.licensesOf(holder) })
    }

    @Test
    fun `revoke suspends and revokes in one entry, ends the grants, tells the subusers and the listener once`() {
        val product = fixture.product()
        val license = assertIs<LicenseResult.Granted>(grant(product)).license
        fixture.subuser(license.id, subuser)
        fixture.subuser(license.id, 3000L, SubuserStatus.PENDING)

        val result = revoke(product)

        assertEquals(LicenseResult.Revoked(licenses = 1, subusersEnded = 1), result)
        assertEquals(LicenseStatus.REVOKED, stored(license.id).status)
        assertTrue(stored(license.id).staffSuspended)
        assertEquals(mapOf(subuser to "ENDED", 3000L to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(1, dms.to(subuser).size)
        assertEquals(emptyList(), dms.to(3000L))
        assertEquals(emptyList(), dms.to(holder))
        assertTrue(subuser in fixture.reconciled)
        assertEquals(listOf(license.id), fixture.inactive)
        val revocations = history(license.id).filter { it.action.value == "license.revoke" }
        assertEquals(1, revocations.size)
        assertTrue(history(license.id).all { it.reason == reason.text })
    }

    @Test
    fun `revoking again changes and records nothing and the listener is not called twice`() {
        val product = fixture.product()
        val license = assertIs<LicenseResult.Granted>(grant(product)).license
        revoke(product)
        val entries = history(license.id).size

        assertEquals(LicenseResult.NothingToRevoke, revoke(product))

        assertEquals(entries, history(license.id).size)
        assertEquals(listOf(license.id), fixture.inactive)
    }

    @Test
    fun `revoking a license that already expired past its grace does not announce it again`() {
        val product = fixture.product()
        val license = assertIs<LicenseResult.Granted>(grant(product, Duration.ofHours(1))).license
        clock.advance(Duration.ofHours(2))
        runBlocking { fixture.sweep().run() }
        assertEquals(listOf(license.id), fixture.inactive)

        assertIs<LicenseResult.Revoked>(revoke(product))

        assertEquals(listOf(license.id), fixture.inactive)
    }

    @Test
    fun `extend counts from the expiry, or from now once it has passed, and refuses a license without expiry`() {
        val product = fixture.product()
        val license = assertIs<LicenseResult.Granted>(grant(product, Duration.ofDays(10))).license

        val first = assertIs<LicenseResult.Extended>(extend(product, Duration.ofDays(5)))
        assertEquals(license.expiresAt?.plus(Duration.ofDays(5)), first.expiresAt)
        assertEquals(first.expiresAt, stored(license.id).expiresAt)

        clock.advance(Duration.ofDays(40))
        val second = assertIs<LicenseResult.Extended>(extend(product, Duration.ofDays(1)))
        assertEquals(clock.instant().plus(Duration.ofDays(1)), second.expiresAt)

        val forever = fixture.product("tags")
        grant(forever)
        assertEquals(LicenseResult.NoExpiry, extend(forever, Duration.ofDays(1)))
        assertEquals(LicenseResult.NoLicense, extend(fixture.product("pets"), Duration.ofDays(1)))
        val extensions = history(license.id).filter { it.action.value == "license.set_expiry" }
        assertEquals(2, extensions.size)
        assertTrue(extensions.all { it.reason == reason.text })
    }

    @Test
    fun `an extension re-arms the warnings`() {
        val product = fixture.product()
        val license = assertIs<LicenseResult.Granted>(grant(product, Duration.ofDays(8))).license

        clock.advance(Duration.ofDays(2))
        runBlocking { fixture.sweep().run() }
        assertEquals(1, dms.to(holder).size)
        assertEquals(mapOf("WARN_7D" to true), fixture.notices(license.id))

        assertIs<LicenseResult.Extended>(extend(product, Duration.ofDays(30)))
        runBlocking { fixture.sweep().run() }
        assertEquals(1, dms.to(holder).size)

        clock.advance(Duration.ofDays(31))
        runBlocking { fixture.sweep().run() }
        assertEquals(2, dms.to(holder).size)
    }

    @Test
    fun `staff cannot grant or extend their own license and nothing is written`() {
        val product = fixture.product()
        val own = Actor.Staff(holder)
        val license = assertIs<LicenseResult.Granted>(grant(product, Duration.ofDays(10))).license
        val entries = history(license.id).size

        assertEquals(LicenseResult.SelfAction, runBlocking { service.extend(own, reason, product, holder, Duration.ofDays(5)) })
        assertEquals(LicenseResult.SelfAction, runBlocking { service.grant(own, reason, product, holder, null) })
        assertEquals(LicenseResult.SelfAction, runBlocking { service.grant(own, reason, fixture.product("tags"), holder, null) })

        assertEquals(license.expiresAt, stored(license.id).expiresAt)
        assertEquals(entries, history(license.id).size)
        assertEquals(listOf(license.id), runBlocking { fixture.licenses.licensesOf(holder) }.map { it.id })
    }

    @Test
    fun `a revoked license cannot be extended`() {
        val product = fixture.product()
        grant(product, Duration.ofDays(3))
        revoke(product)

        assertEquals(LicenseResult.NoLicense, extend(product, Duration.ofDays(3)))
    }

    @Test
    fun `the policy is changed with the product locked and recorded once`() {
        val product = fixture.product()

        val change = runBlocking { service.setPolicy(staff, reason, product, AccessPolicyPatch(graceHours = 24, subuserLimit = 2)) }

        assertEquals(AccessPolicyChange.Changed(AccessPolicy(graceHours = 24, subuserLimit = 2)), change)
        assertEquals(AccessPolicyChange.MissingProduct, runBlocking { service.setPolicy(staff, reason, 99_999L, AccessPolicyPatch(graceHours = 1)) })
        val unchanged = runBlocking { service.setPolicy(staff, reason, product, AccessPolicyPatch(graceHours = 24)) }
        assertIs<AccessPolicyChange.Unchanged>(unchanged)
    }
}
