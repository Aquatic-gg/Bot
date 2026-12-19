package gg.aquatic.bot.privacy

import gg.aquatic.bot.assets.AssetTable
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseChange
import gg.aquatic.bot.subuser.SubuserStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

@Tag("integration")
class ErasureServiceIT {
    private val fixture = ExpiryFixture()
    private val database = fixture.database
    private val clock = fixture.clock
    private val cleared = mutableListOf<Long>()
    private val service = ErasureService(database, clock, clearPending = { cleared += it }) { userId ->
        assertEquals(emptyList(), fixture.licenses.licensesOf(userId))
        fixture.reconciled += userId
    }
    private val audit = AuditLog(database)
    private val member = 913L
    private val staff = 712L

    @Test
    fun `a pre-cancelled confirmation never consumes the request`() = runBlocking {
        val request = service.request(member)
        launch {
            cancel()
            service.confirm(request, staff, reviewed = true)
        }.join()
        assertEquals(member, service.subjectOf(request))
        assertEquals(emptyList(), fixture.reconciled)
    }

    @Test
    fun `cancellation while waiting for the request row does not lose a committed role update`() = runBlocking {
        val request = service.request(member)
        val work = fixture.openObserver().use { observer ->
            observer.autoCommit = false
            observer.prepareStatement("SELECT id FROM erasure_requests WHERE id = ? FOR UPDATE").use { statement ->
                statement.setLong(1, request)
                statement.executeQuery().use { rows -> check(rows.next()) }
            }
            val confirming = launch(Dispatchers.IO) { service.confirm(request, staff, reviewed = true) }
            val blocked = "SELECT pid FROM pg_locks WHERE NOT granted AND pg_backend_pid() = ANY(pg_blocking_pids(pid))"
            observer.prepareStatement(blocked).use { statement ->
                withTimeout(15_000) {
                    while (!statement.executeQuery().use { it.next() }) delay(10)
                }
            }
            confirming.cancel()
            observer.rollback()
            confirming
        }
        work.join()
        assertNull(service.subjectOf(request))
        assertEquals(listOf(member), fixture.reconciled)
    }

    @Test
    fun `checking dependencies leaves the schema types non-nullable`() = runBlocking {
        database.transaction { ErasureData(this, member).hasOpenCases(clock.instant().atOffset(ZoneOffset.UTC)) }
        assertFalse(ErasureCutoffTable.digest.columnType.nullable)
        assertFalse(ErasureRequestTable.expiresAt.columnType.nullable)
    }

    @Test
    fun `the daily cleanup protects in-flight denials but drops fully settled cutoffs`() = runBlocking {
        assertEquals(ErasureResult.ERASED, service.confirm(service.request(member), staff, reviewed = true))
        service.purgeExpired()
        assertEquals(1L, database.transaction { ErasureCutoffTable.selectAll().count() })
        clock.advance(Duration.ofDays(1).plusSeconds(1))
        service.purgeExpired()
        assertEquals(0L, database.transaction { ErasureCutoffTable.selectAll().count() })
    }

    @Test
    fun `a repeat request does not extend consent or allow an old confirmation on the replacement`() = runBlocking {
        val first = service.request(member)
        clock.advance(Duration.ofHours(23))
        assertEquals(first, service.request(member))
        assertEquals(member, service.subjectOf(first))
        clock.advance(Duration.ofHours(1))
        assertNull(service.subjectOf(first))
        assertEquals(ErasureResult.INVALID, service.confirm(first, staff, reviewed = true))
        assertEquals(emptyList(), cleared)
        val next = service.request(member)
        assertNotEquals(first, next)
        assertEquals(ErasureResult.INVALID, service.confirm(first, staff, reviewed = true))
        assertEquals(member, service.subjectOf(next))
    }

    @Test
    fun `expired request identities are purged even without a new request`() = runBlocking {
        service.request(member)
        clock.advance(Duration.ofDays(1))
        val fresh = service.request(99L)
        service.purgeExpired()
        assertEquals(listOf(fresh), database.transaction { ErasureRequestTable.selectAll().map { it[ErasureRequestTable.id] } })
    }

    @Test
    fun `a different reviewer and the explicit acknowledgement are required`() = runBlocking {
        val id = service.request(member)
        assertEquals(ErasureResult.SELF, service.confirm(id, member, reviewed = true))
        assertEquals(ErasureResult.REVIEW_REQUIRED, service.confirm(id, staff, reviewed = false))
        assertEquals(member, service.subjectOf(id))
    }

    @Test
    fun `only one staff confirmation consumes the request`() = runBlocking {
        val id = service.request(member)
        val results = awaitAll(
            async { service.confirm(id, staff, reviewed = true) },
            async { service.confirm(id, 843L, reviewed = true) },
        )
        assertEquals(setOf(ErasureResult.ERASED, ErasureResult.INVALID), results.toSet())
        assertNull(service.subjectOf(id))
    }

    @Test
    fun `grace protects the license then erasure hides it from staff and prevents renewal`() = runBlocking {
        val request = service.request(member)
        val license = fixture.license(fixture.product(grace = 2), member, clock.instant())
        val target = AuditTarget(AuditTargetKind.LICENSE, license.id)
        val before = audit.history(target).single()
        assertEquals(ErasureResult.BLOCKED, service.confirm(request, staff, reviewed = true))
        assertEquals(emptyList(), cleared)
        assertEquals(emptyList(), fixture.reconciled)
        assertEquals(listOf(license), fixture.licenses.licensesOf(member))
        clock.advance(Duration.ofHours(2))
        assertEquals(ErasureResult.ERASED, service.confirm(request, staff, reviewed = true))
        assertEquals(listOf(member), cleared)
        assertEquals(listOf(member), fixture.reconciled)
        assertEquals(emptyList(), fixture.licenses.licensesOf(member))
        assertEquals(emptyList(), database.transaction { fixture.licenses.read(this, listOf(license.id)) })
        assertEquals(LicenseChange.Missing, fixture.renew(license.id, clock.instant().plusSeconds(600)))
        fixture.sweep().run()
        assertEquals(emptyMap(), fixture.notices(license.id))
        assertEquals(before, audit.history(target).single())
        assertEquals(emptyList(), audit.historyOfUser(member))
        val erased = audit.history(AuditTarget(AuditTargetKind.USER, checkNotNull(before.affectedSubject))).single()
        assertEquals("privacy.erase", erased.action.value)
        assertEquals(Actor.Staff(staff), erased.actor)
    }

    @Test
    fun `live shares and invitations defer erasure but stale invitations do not`() = runBlocking {
        val license = fixture.license(fixture.product(), 72L, null)
        fixture.subuser(license.id, member)
        fixture.subuser(license.id, 923L, SubuserStatus.PENDING)
        assertEquals(ErasureResult.BLOCKED, service.confirm(service.request(member), staff, reviewed = true))
        assertEquals(ErasureResult.BLOCKED, service.confirm(service.request(923L), staff, reviewed = true))
        clock.advance(Duration.ofDays(7))
        assertEquals(ErasureResult.ERASED, service.confirm(service.request(923L), staff, reviewed = true))
        assertEquals(mapOf(member to "ACTIVE"), fixture.grantStatuses(license.id))
    }

    @Test
    fun `a failed unlink rolls back the archived license and keeps the request actionable`() = runBlocking {
        val license = fixture.license(fixture.product(), member, clock.instant().minusSeconds(1))
        val id = service.request(member)
        database.transaction { exec("ALTER TABLE subjects ADD CONSTRAINT force_rollback CHECK (discord_user_id IS NOT NULL)") }
        val failure = assertFailsWith<ExposedSQLException> { service.confirm(id, staff, reviewed = true) }
        assertEquals(emptyList(), cleared)
        assertEquals("23514", failure.sqlState)
        assertEquals(emptyList(), fixture.reconciled)
        assertEquals(listOf(license), fixture.licenses.licensesOf(member))
        assertEquals(member, service.subjectOf(id))
        assertEquals(0, audit.historyOfUser(member).count { it.action.value == "privacy.erase" })
        database.transaction { exec("ALTER TABLE subjects DROP CONSTRAINT force_rollback") }
        assertEquals(ErasureResult.ERASED, service.confirm(id, staff, reviewed = true))
    }

    @Test
    fun `erasure deletes the member's unlock grants and download records and keeps those of others`() = runBlocking {
        val productId = fixture.product()
        val other = 5150L
        val assetId = database.transaction {
            AssetTable.insert {
                it[AssetTable.productId] = productId
                it[title] = "Pack"
                it[kind] = "CONFIG"
                it[access] = "OPEN"
            }[AssetTable.id]
        }
        database.transaction {
            for (user in listOf(member, other)) {
                exec("INSERT INTO asset_unlock_grants (member_discord_id, product_id, source) VALUES ($user, $productId, 'STAFF')")
                exec(
                    "INSERT INTO asset_downloads (id, asset_id, member_discord_id, expires_at) " +
                        "VALUES (gen_random_uuid(), $assetId, $user, now() + interval '5 minutes')",
                )
                exec(
                    "INSERT INTO asset_review_checks (member_discord_id, product_id, marketplace, outcome, checked_at) " +
                        "VALUES ($user, $productId, 'BUILTBYBIT', 'NOT_REVIEWED', now())",
                )
            }
        }

        assertEquals(ErasureResult.ERASED, service.confirm(service.request(member), staff, reviewed = true))

        val remaining = database.transaction {
            val grants = exec("SELECT member_discord_id FROM asset_unlock_grants") { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
            val downloads = exec("SELECT member_discord_id FROM asset_downloads") { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
            val checks = exec("SELECT member_discord_id FROM asset_review_checks") { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
            Triple(grants, downloads, checks)
        }
        assertEquals(Triple(listOf(other), listOf(other), listOf(other)), remaining)
    }

    @Test
    fun `erasing a staff identity keeps the audit entry without a visible actor`() = runBlocking {
        val license = fixture.license(fixture.product(), member, null)
        val target = AuditTarget(AuditTargetKind.LICENSE, license.id)
        val original = audit.history(target).single()
        val actor = (original.actor as Actor.Staff).discordUserId
        assertEquals(ErasureResult.ERASED, service.confirm(service.request(actor), staff, reviewed = true))
        assertEquals(original.copy(actor = null), audit.history(target).single())
        assertEquals(listOf(license), fixture.licenses.licensesOf(member))
    }
}
