package gg.aquatic.bot.subuser

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.reconcile.SubuserGrant
import gg.aquatic.bot.testkit.MutableClock
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class SubuserGrantStoreIT {
    private val database = PostgresTestDatabase.startedService()
    private val audited = AuditedTransactions(database)
    private val log = AuditLog(database)
    private val clock = MutableClock()
    private val store = SubuserGrantStore(clock)
    private val licenses = LicenseStore(database)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val productId = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input("crates", "Crates", null, 7L, "https://example.com/v", "1.21")).value
        assertIs<ProductResult.Ok<Product>>(ProductService(audited).create(staff, reason, input)).value.id
    }

    private fun license(holder: Long = 1L): Long = runBlocking {
        audited.write(staff, reason) { licenses.create(it, productId, holder, LicenseSource.MANUAL) }.id
    }

    private fun grant(licenseId: Long, subuser: Long, status: SubuserStatus): Long = runBlocking {
        database.transaction {
            SubuserGrantTable.insert {
                it[SubuserGrantTable.licenseId] = licenseId
                it[subuserDiscordId] = subuser
                it[SubuserGrantTable.status] = status.name
            }[SubuserGrantTable.id]
        }
    }

    private fun endAll(licenseId: Long, kind: SubuserEndKind): List<Long> = runBlocking {
        audited.write(staff, reason) { store.endAll(it, licenseId, kind) }
    }

    private fun rows(licenseId: Long) = runBlocking {
        database.transaction {
            SubuserGrantTable.selectAll().where { SubuserGrantTable.licenseId eq licenseId }.associate {
                it[SubuserGrantTable.subuserDiscordId] to Triple(it[SubuserGrantTable.status], it[SubuserGrantTable.endKind], it[SubuserGrantTable.endedAt])
            }
        }
    }

    @Test
    fun `the reconciler seam sees active grants only`() {
        val shared = license()
        grant(shared, 10L, SubuserStatus.ACTIVE)
        grant(shared, 11L, SubuserStatus.PENDING)
        val finished = license(2L)
        grant(finished, 12L, SubuserStatus.ACTIVE)
        endAll(finished, SubuserEndKind.EXPIRED)

        val seen = runBlocking { database.transaction { store.all() } }

        assertEquals(listOf(SubuserGrant(shared, 10L)), seen)
    }

    @Test
    fun `the per-member seam reads only that member's active grants among other members' rows`() {
        val first = license()
        val second = license(2L)
        grant(first, 10L, SubuserStatus.ACTIVE)
        grant(second, 10L, SubuserStatus.ACTIVE)
        grant(first, 11L, SubuserStatus.ACTIVE)
        grant(second, 12L, SubuserStatus.PENDING)

        val seen = runBlocking { database.transaction { store.of(10L).toSet() to store.of(12L) } }

        assertEquals(setOf(SubuserGrant(first, 10L), SubuserGrant(second, 10L)), seen.first)
        assertEquals(emptyList(), seen.second)
    }

    @Test
    fun `endAll ends open grants at the clock time with the kind and returns only the users who had access`() {
        val shared = license()
        grant(shared, 10L, SubuserStatus.ACTIVE)
        grant(shared, 11L, SubuserStatus.PENDING)
        clock.advance(Duration.ofDays(3))

        val ended = endAll(shared, SubuserEndKind.LICENSE_ENDED)

        assertEquals(listOf(10L), ended)
        val stored = rows(shared)
        assertEquals(setOf(10L, 11L), stored.keys)
        stored.values.forEach { (status, kind, endedAt) ->
            assertEquals("ENDED", status)
            assertEquals("LICENSE_ENDED", kind)
            assertEquals(clock.instant().atOffset(ZoneOffset.UTC), endedAt)
        }
        assertEquals(emptyList(), runBlocking { database.transaction { store.all() } })
    }

    @Test
    fun `each ended grant records a subuser end entry naming the subuser by subject`() {
        val shared = license()
        grant(shared, 10L, SubuserStatus.ACTIVE)
        grant(shared, 11L, SubuserStatus.ACTIVE)

        endAll(shared, SubuserEndKind.REMOVED)

        val ends = runBlocking { log.history(AuditTarget(AuditTargetKind.LICENSE, shared)) }.filter { it.action.value == "subuser.end" }
        assertEquals(2, ends.size)
        assertEquals(2, ends.mapNotNull { it.affectedSubject }.toSet().size)
        ends.forEach {
            assertEquals(mapOf<String, String?>("status" to "ACTIVE"), it.before?.values)
            assertEquals(mapOf<String, String?>("status" to "ENDED", "end_kind" to "REMOVED"), it.after?.values)
        }
    }

    @Test
    fun `a license without open grants ends nothing, and ended grants are left as they were`() {
        val shared = license()
        grant(shared, 10L, SubuserStatus.ACTIVE)
        endAll(shared, SubuserEndKind.REMOVED)
        val firstEndedAt = rows(shared).getValue(10L).third
        clock.advance(Duration.ofDays(1))

        val again = runBlocking { audited.write(staff, reason) { scope -> store.endAll(scope, shared, SubuserEndKind.EXPIRED).also { scope.noChange() } } }

        assertEquals(emptyList(), again)
        assertEquals(Triple("ENDED", "REMOVED", firstEndedAt), rows(shared).getValue(10L))
    }

    @Test
    fun `an ended grant frees the user to be invited again while an open one cannot be doubled`() {
        val shared = license()
        grant(shared, 10L, SubuserStatus.ACTIVE)
        val doubled = runCatching { grant(shared, 10L, SubuserStatus.PENDING) }
        assertTrue(doubled.isFailure)

        endAll(shared, SubuserEndKind.REMOVED)

        grant(shared, 10L, SubuserStatus.PENDING)
    }
}
