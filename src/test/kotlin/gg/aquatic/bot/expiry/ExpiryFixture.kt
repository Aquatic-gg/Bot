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
import gg.aquatic.bot.product.ListingInput
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRoleListener
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.subuser.SubuserEndKind
import gg.aquatic.bot.subuser.SubuserGrantStore
import gg.aquatic.bot.subuser.SubuserGrantTable
import gg.aquatic.bot.subuser.SubuserStatus
import gg.aquatic.bot.testkit.FakeDirectMessages
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.test.assertIs

/** A migrated database, a controllable clock and recorders for everything the sweep reaches outside the database. */
internal class ExpiryFixture {
    private val config = PostgresTestDatabase.freshConfig()
    val database = PostgresTestDatabase.startedService(config)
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

    fun openObserver(): Connection = DriverManager.getConnection(config.databaseUrl, config.databaseUser, config.databasePassword)

    /** Polls until some backend of this database is parked on a row lock another transaction holds, so the order is not left to timing. */
    fun awaitLockWait(timeoutSeconds: Long = 30) {
        openObserver().use { observer ->
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
            while (!lockWaiting(observer)) {
                check(System.nanoTime() < deadline) { "no transaction ever waited for a row lock" }
                Thread.onSpinWait()
            }
        }
    }

    private fun lockWaiting(observer: Connection): Boolean =
        observer.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT 1 FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid " +
                    "WHERE NOT l.granted AND a.datname = current_database() AND a.pid <> pg_backend_pid()",
            ).use { it.next() }
        }

    /** A new sweep on the same database, as after a restart. */
    fun sweep(listener: LicenseInactiveListener = LicenseInactiveListener { licenseId, _, _ -> inactive += licenseId }) =
        LicenseExpirySweep(
            database,
            audited,
            policies,
            grants,
            dms,
            ReconcileTrigger { reconciled += it },
            listener,
            clock,
        )

    fun product(slug: String = "crates", grace: Int = 0): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, "https://example.com/v", "1.21")).value
        val id = assertIs<ProductResult.Ok<Product>>(ProductService(audited).create(staff, reason, input)).value.id
        if (grace > 0) audited.write(staff, reason) { policies.set(it, id, AccessPolicy(graceHours = grace)) }
        id
    }

    fun voxelListing(resource: Long, slug: String = "crates") = runBlocking {
        val listing = ProductRules.listing(Marketplace.POLYMART, "https://voxel.shop/product/$resource", "10", "USD")
        val input = assertIs<Validation.Valid<ListingInput>>(listing).value
        assertIs<ProductResult.Ok<Product>>(ProductService(audited).setListing(staff, reason, slug, input))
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
                val now = clock.instant().atOffset(ZoneOffset.UTC)
                it[invitedAt] = now
                if (status != SubuserStatus.PENDING) it[acceptedAt] = now
                if (status == SubuserStatus.ENDED) {
                    it[endedAt] = now
                    it[endKind] = SubuserEndKind.LICENSE_ENDED.name
                }
            }
        }
    }

    fun grantStatuses(licenseId: Long): Map<Long, String> = runBlocking {
        database.transaction {
            SubuserGrantTable.selectAll().where { SubuserGrantTable.licenseId eq licenseId }
                .associate { checkNotNull(it[SubuserGrantTable.subuserDiscordId]) to it[SubuserGrantTable.status] }
        }
    }

    fun notices(licenseId: Long): Map<String, Boolean> = runBlocking {
        database.transaction {
            LicenseNoticeTable.selectAll().where { LicenseNoticeTable.licenseId eq licenseId }
                .associate { it[LicenseNoticeTable.kind] to it[LicenseNoticeTable.delivered] }
        }
    }
}
