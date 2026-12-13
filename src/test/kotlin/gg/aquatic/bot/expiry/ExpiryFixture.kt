package gg.aquatic.bot.expiry

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.AccessPolicy
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRoleListener
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.subuser.SubuserGrantStore
import gg.aquatic.bot.subuser.SubuserGrantTable
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.testkit.FakeDirectMessages
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Instant
import kotlin.test.assertIs

/** A migrated database, a controllable clock and recorders for everything the sweep reaches outside the database. */
internal class ExpiryFixture {
    val database = PostgresTestDatabase.startedService()
    val audited = AuditedTransactions(database)
    val clock = MutableClock()
    val dms = FakeDirectMessages()
    val reconciled = mutableListOf<Long>()
    val inactive = mutableListOf<Long>()
    val licenses = LicenseStore(database)
    val policies = AccessPolicyStore(ProductRoleListener.None)
    val grants = SubuserGrantStore(clock)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    /** A new sweep on the same database, as after a restart. */
    fun sweep() = LicenseExpirySweep(
        database,
        audited,
        policies,
        grants,
        dms,
        ReconcileTrigger { reconciled += it },
        LicenseInactiveListener { licenseId, _, _ -> inactive += licenseId },
        clock,
    )

    fun product(slug: String = "crates", grace: Int = 0): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, "https://example.com/v", "1.21")).value
        val id = assertIs<ProductResult.Ok<Product>>(ProductService(audited).create(staff, reason, input)).value.id
        if (grace > 0) audited.write(staff, reason) { policies.set(it, id, AccessPolicy(graceHours = grace)) }
        id
    }

    fun license(productId: Long, holder: Long, expiresAt: Instant?): License = runBlocking {
        audited.write(staff, reason) { licenses.create(it, productId, holder, LicenseSource.MANUAL, expiresAt) }
    }

    fun renew(licenseId: Long, expiresAt: Instant) = runBlocking {
        audited.write(staff, reason) { licenses.setExpiry(it, licenseId, expiresAt) }
    }

    fun subuser(licenseId: Long, user: Long, status: SubuserStatus = SubuserStatus.ACTIVE) = runBlocking {
        database.transaction {
            SubuserGrantTable.insert {
                it[SubuserGrantTable.licenseId] = licenseId
                it[subuserDiscordId] = user
                it[SubuserGrantTable.status] = status.name
            }
        }
    }

    fun grantStatuses(licenseId: Long): Map<Long, String> = runBlocking {
        database.transaction {
            SubuserGrantTable.selectAll().where { SubuserGrantTable.licenseId eq licenseId }
                .associate { it[SubuserGrantTable.subuserDiscordId] to it[SubuserGrantTable.status] }
        }
    }

    fun notices(licenseId: Long): Map<String, Boolean> = runBlocking {
        database.transaction {
            LicenseNoticeTable.selectAll().where { LicenseNoticeTable.licenseId eq licenseId }
                .associate { it[LicenseNoticeTable.kind] to it[LicenseNoticeTable.delivered] }
        }
    }
}
