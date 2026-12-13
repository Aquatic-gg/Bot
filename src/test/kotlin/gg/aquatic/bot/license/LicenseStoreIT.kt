package gg.aquatic.bot.license

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Tag("integration")
class LicenseStoreIT {
    private val database = PostgresTestDatabase.startedService()
    private val audited = AuditedTransactions(database)
    private val log = AuditLog(database)
    private val triggered = mutableListOf<Long>()
    private val store = LicenseStore(database) { triggered += it }
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val holder = 424242L

    private fun product(slug: String = "crates"): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, "https://example.com/v", "1.21")).value
        assertIs<ProductResult.Ok<Product>>(ProductService(audited).create(staff, reason, input)).value.id
    }

    private fun history(id: Long) = runBlocking { log.history(AuditTarget(AuditTargetKind.LICENSE, id)) }

    private fun rawAuditText(): String = runBlocking {
        database.transaction {
            exec("SELECT string_agg(coalesce(before_state, '') || coalesce(after_state, ''), ' ') FROM audit_log") {
                it.next()
                it.getString(1).orEmpty()
            }.orEmpty()
        }
    }

    @Test
    fun `the audit snapshot names the holder by subject and never by Discord id`() = runBlocking {
        val productId = product()

        val created = audited.write(staff, reason) { store.create(it, productId, holder, LicenseSource.BUILTBYBIT) }

        val entry = history(created.id).single()
        assertEquals("license.create", entry.action.value)
        val subject = assertNotNull(entry.affectedSubject)
        val after = assertNotNull(entry.after).values
        assertEquals("subject:$subject", after["holder"])
        assertEquals(mapOf("product" to "$productId", "source" to "BUILTBYBIT", "status" to "ACTIVE", "staff_suspended" to "false"), after - "holder" - "expires_at")
        assertFalse(holder.toString() in rawAuditText(), "raw Discord id leaked into a snapshot")
    }

    @Test
    fun `each change records its before and after and triggers the holder once after commit`() = runBlocking {
        val productId = product()
        val created = audited.write(staff, reason) { store.create(it, productId, holder, LicenseSource.MANUAL) }
        assertEquals(listOf(holder), triggered)
        val expiry = Instant.parse("2031-01-01T00:00:00Z")

        audited.write(staff, reason) { store.setStatus(it, created.id, LicenseStatus.REVOKED) }
        audited.write(staff, reason) { store.setStaffSuspended(it, created.id, true) }
        val updated = assertIs<LicenseChange.Changed>(audited.write(staff, reason) { store.setExpiry(it, created.id, expiry) }).license

        assertEquals(LicenseStatus.REVOKED, updated.status)
        assertEquals(true, updated.staffSuspended)
        assertEquals(expiry, updated.expiresAt)
        assertEquals(listOf(holder, holder, holder, holder), triggered)
        val entries = history(created.id)
        assertEquals(listOf("license.create", "license.set_status", "license.set_staff_suspended", "license.set_expiry"), entries.map { it.action.value })
        assertEquals(mapOf<String, String?>("status" to "ACTIVE"), entries[1].before?.values)
        assertEquals(mapOf<String, String?>("status" to "REVOKED"), entries[1].after?.values)
        assertEquals(mapOf<String, String?>("expires_at" to null), entries[3].before?.values)
        assertEquals(mapOf<String, String?>("expires_at" to expiry.toString()), entries[3].after?.values)
    }

    @Test
    fun `a rolled back write leaves no license and triggers nobody`() = runBlocking {
        val productId = product()

        assertFailsWith<IllegalStateException> {
            audited.write(staff, reason) {
                store.create(it, productId, holder, LicenseSource.MANUAL)
                error("later step failed")
            }
        }

        assertEquals(emptyList(), store.licensesOf(holder))
        assertEquals(emptyList(), triggered)
    }

    @Test
    fun `every writer answers unchanged for the value it already has and the write neither fails nor records`() = runBlocking {
        val productId = product()
        val created = audited.write(staff, reason) { store.create(it, productId, holder, LicenseSource.MANUAL) }
        triggered.clear()

        val status = audited.write(staff, reason) { store.setStatus(it, created.id, LicenseStatus.ACTIVE) }
        val suspended = audited.write(staff, reason) { store.setStaffSuspended(it, created.id, false) }
        val expiry = audited.write(staff, reason) { store.setExpiry(it, created.id, null) }

        assertEquals(LicenseChange.Unchanged(created), status)
        assertEquals(LicenseChange.Unchanged(created), suspended)
        assertEquals(LicenseChange.Unchanged(created), expiry)
        assertEquals(listOf("license.create"), history(created.id).map { it.action.value })
        assertEquals(emptyList(), triggered)
    }

    @Test
    fun `every writer answers missing for an unknown license and the write neither fails nor records`() = runBlocking {
        val results = audited.write(staff, reason) { scope ->
            listOf(
                store.setStatus(scope, 999L, LicenseStatus.REVOKED),
                store.setStaffSuspended(scope, 999L, true),
                store.setExpiry(scope, 999L, Instant.parse("2031-01-01T00:00:00Z")),
            )
        }

        assertEquals(listOf(LicenseChange.Missing, LicenseChange.Missing, LicenseChange.Missing), results)
        assertEquals(emptyList(), triggered)
    }

    @Test
    fun `reads give a holder's licenses and only those that grant now`() = runBlocking {
        val crates = product("crates")
        val tags = product("tags")
        val now = Instant.parse("2030-06-01T00:00:00Z")
        val active = audited.write(staff, reason) { store.create(it, crates, holder, LicenseSource.MANUAL) }
        val open = audited.write(staff, reason) { store.create(it, tags, holder, LicenseSource.POLYMART, now.plusSeconds(1)) }
        audited.write(staff, reason) { store.create(it, crates, 7L, LicenseSource.MANUAL, now) }
        val revoked = audited.write(staff, reason) { store.create(it, tags, 8L, LicenseSource.SPIGOTMC) }
        audited.write(staff, reason) { store.setStatus(it, revoked.id, LicenseStatus.REVOKED) }
        val suspended = audited.write(staff, reason) { store.create(it, tags, 9L, LicenseSource.MANUAL) }
        audited.write(staff, reason) { store.setStaffSuspended(it, suspended.id, true) }

        assertEquals(listOf(active.id, open.id), store.licensesOf(holder).map { it.id })
        assertEquals(listOf(active.id, open.id), store.allGranting(now).map { it.id })
        assertTrue(store.licensesOf(holder).all { it.grants(now) })
        assertEquals(emptyList(), store.licensesOf(555L))
    }

    @Test
    fun `relevantTo reads the user's own and the shared licenses and no one else's`() = runBlocking {
        val crates = product("crates")
        val own = audited.write(staff, reason) { store.create(it, crates, holder, LicenseSource.MANUAL) }
        val shared = audited.write(staff, reason) { store.create(it, crates, 7L, LicenseSource.MANUAL) }
        audited.write(staff, reason) { store.create(it, crates, 8L, LicenseSource.MANUAL) }
        audited.write(staff, reason) { store.setStatus(it, own.id, LicenseStatus.REVOKED) }

        val read = database.transaction { store.relevantTo(this, holder, listOf(shared.id)) }
        val ownOnly = database.transaction { store.relevantTo(this, holder, emptyList()) }

        assertEquals(listOf(own.id, shared.id), read.map { it.id })
        assertEquals(listOf(own.id), ownOnly.map { it.id })
    }
}
