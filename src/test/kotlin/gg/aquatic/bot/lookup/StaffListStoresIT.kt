package gg.aquatic.bot.lookup

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Subjects
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.License
import gg.aquatic.bot.license.LicenseCursor
import gg.aquatic.bot.license.LicenseFilter
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseSort
import gg.aquatic.bot.license.LicenseState
import gg.aquatic.bot.license.LicenseStatus
import gg.aquatic.bot.license.ListedLicense
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.punishment.ActivePunishment
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentIssue
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.subuser.ListedGrant
import gg.aquatic.bot.subuser.SubuserGrantFilter
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.subuser.SubuserStatus
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.core.statements.StatementInterceptor
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.junit.jupiter.api.Tag
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class StaffListStoresIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val database = fixture.database
    private val now = clock.instant()
    private val punishments = PunishmentStore(
        database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger { fixture.reconciled += it }, fixture.dms, LicenseInactiveListener { id, _, _ -> fixture.inactive += id }),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        clock,
    )

    private fun <T> read(block: JdbcTransaction.() -> T): T = runBlocking { database.transaction { block() } }

    private fun page(filter: LicenseFilter = LicenseFilter(), sort: LicenseSort = LicenseSort.NEWEST, cursor: LicenseCursor? = null, limit: Int = 50) =
        read { fixture.licenses.page(this, filter, sort, cursor, limit, now) }

    private fun ids(rows: List<ListedLicense>) = rows.map { it.id }

    private class Fixtures(val crates: Long, val kits: Long, val all: Map<String, License>)

    private fun matrix(): Fixtures {
        val crates = fixture.product("crates")
        val kits = fixture.product("kits")
        val day = Duration.ofDays(1)
        val all = mapOf(
            "lifetime" to fixture.license(crates, 1L, null),
            "future" to fixture.license(crates, 1L, now + day),
            "past" to fixture.license(crates, 2L, now - day),
            "suspended" to fixture.license(kits, 1L, now + day.multipliedBy(2)),
            "revoked" to fixture.license(kits, 2L, null),
            "refunded" to fixture.license(kits, 2L, now + day + Duration.ofNanos(1000)),
            "tied" to fixture.license(crates, 2L, now + day),
            "suspendedPast" to fixture.license(kits, 1L, now - day.multipliedBy(2)),
        )
        runBlocking {
            fixture.audited.write(staff, reason) {
                fixture.licenses.setStaffSuspended(it, all.getValue("suspended").id, true)
                fixture.licenses.setStaffSuspended(it, all.getValue("suspendedPast").id, true)
                fixture.licenses.revoke(it, all.getValue("revoked").id)
                fixture.licenses.setStatus(it, all.getValue("refunded").id, LicenseStatus.REFUNDED)
            }
        }
        return Fixtures(crates, kits, all)
    }

    private fun Fixtures.idsOf(vararg names: String) = names.map { all.getValue(it).id }

    @Test
    fun `each license filter and a combination return exactly the matching licenses`() {
        val f = matrix()
        assertEquals(f.idsOf("lifetime", "future", "past", "tied").sortedDescending(), ids(page(LicenseFilter(productId = f.crates))))
        assertEquals(f.idsOf("lifetime", "future", "suspended", "suspendedPast").sortedDescending(), ids(page(LicenseFilter(holderDiscordId = 1L))))
        assertEquals(f.idsOf("lifetime", "future", "tied").sortedDescending(), ids(page(LicenseFilter(state = LicenseState.ACTIVE))))
        assertEquals(f.idsOf("past"), ids(page(LicenseFilter(state = LicenseState.EXPIRED))))
        assertEquals(f.idsOf("suspended", "suspendedPast").sortedDescending(), ids(page(LicenseFilter(state = LicenseState.SUSPENDED))))
        assertEquals(f.idsOf("revoked"), ids(page(LicenseFilter(state = LicenseState.REVOKED))))
        assertEquals(f.idsOf("refunded"), ids(page(LicenseFilter(state = LicenseState.REFUNDED))))
        assertEquals(
            f.idsOf("past", "suspendedPast").sortedDescending(),
            ids(page(LicenseFilter(expiresBefore = now))),
        )
        assertEquals(
            f.idsOf("tied", "past").sortedDescending(),
            ids(page(LicenseFilter(productId = f.crates, holderDiscordId = 2L, expiresBefore = now + Duration.ofDays(2)))),
        )
        assertEquals(f.idsOf("future", "tied").sortedDescending(), ids(page(LicenseFilter(productId = f.crates, state = LicenseState.ACTIVE, expiresBefore = now + Duration.ofDays(2)))))
    }

    @Test
    fun `the state filters partition the licenses and agree with the Kotlin state of each row`() {
        matrix()
        val everything = page()
        val byState = LicenseState.entries.associateWith { ids(page(LicenseFilter(state = it))) }
        assertEquals(everything.map { it.id }.sorted(), byState.values.flatten().sorted())
        assertEquals(byState.values.sumOf { it.size }, everything.size)
        for (row in everything) {
            assertTrue(row.id in byState.getValue(row.state(now)), "license ${row.id} is ${row.state(now)} but the filter disagrees")
        }
    }

    @Test
    fun `newest and expiry pages concatenate to the full ordered read, with ties and lifetime licenses last`() {
        val f = matrix()
        val newest = f.all.values.map { it.id }.sortedDescending()
        assertEquals(newest, ids(page()))
        val expiry = f.idsOf("suspendedPast", "past", "future", "tied", "refunded", "suspended", "lifetime", "revoked")
        assertEquals(expiry, ids(page(sort = LicenseSort.EXPIRY)))

        for (size in 1..3) {
            val byNewest = walk(size, { LicenseCursor.Newest(it.id) }) { cursor, n -> page(cursor = cursor, limit = n) }
            assertEquals(newest, byNewest, "newest, page size $size")
            val byExpiry = walk(size, { LicenseCursor.Expiry(it.expiresAt, it.id) }) { cursor, n -> page(sort = LicenseSort.EXPIRY, cursor = cursor, limit = n) }
            assertEquals(expiry, byExpiry, "expiry, page size $size")
        }
    }

    private fun walk(size: Int, cursorOf: (ListedLicense) -> LicenseCursor, next: (LicenseCursor?, Int) -> List<ListedLicense>): List<Long> {
        val seen = ArrayList<ListedLicense>()
        var cursor: LicenseCursor? = null
        while (seen.size <= 100) {
            val rows = next(cursor, size)
            seen += rows
            if (rows.size < size) return seen.map { it.id }
            cursor = cursorOf(rows.last())
        }
        error("paging does not terminate")
    }

    @Test
    fun `an expiry cursor on a one-microsecond edge neither skips nor repeats`() {
        val f = matrix()
        val edge = f.all.getValue("future")
        val first = page(sort = LicenseSort.EXPIRY, cursor = LicenseCursor.Expiry(edge.expiresAt, edge.id), limit = 2)
        assertEquals(f.idsOf("tied", "refunded"), ids(first))
        val lifetime = f.all.getValue("lifetime")
        assertEquals(f.idsOf("revoked"), ids(page(sort = LicenseSort.EXPIRY, cursor = LicenseCursor.Expiry(null, lifetime.id))))
    }

    @Test
    fun `a cursor of the other sort is refused`() {
        matrix()
        runCatching { page(sort = LicenseSort.EXPIRY, cursor = LicenseCursor.Newest(5L)) }.also { assertTrue(it.exceptionOrNull() is IllegalArgumentException) }
        runCatching { page(sort = LicenseSort.NEWEST, cursor = LicenseCursor.Expiry(null, 5L)) }.also { assertTrue(it.exceptionOrNull() is IllegalArgumentException) }
    }

    @Test
    fun `only active grants and fresh invitations are open, filtered and paged newest first`() {
        val crates = fixture.product("crates")
        val kits = fixture.product("kits")
        val a = fixture.license(crates, 1L, null).id
        val b = fixture.license(kits, 2L, null).id
        fixture.subuser(a, 12L, SubuserStatus.PENDING)
        fixture.subuser(a, 13L, SubuserStatus.ENDED)
        clock.advance(SubuserService.INVITE_LIFETIME.plusHours(1))
        fixture.subuser(a, 10L, SubuserStatus.ACTIVE)
        fixture.subuser(a, 11L, SubuserStatus.PENDING)
        fixture.subuser(b, 14L, SubuserStatus.ACTIVE)
        val freshAfter = clock.instant().minus(SubuserService.INVITE_LIFETIME)
        fun open(filter: SubuserGrantFilter = SubuserGrantFilter(), before: Long? = null, limit: Int = 50) =
            read { fixture.grants.openPage(this, filter, before, limit, freshAfter) }
        fun grantees(rows: List<ListedGrant>) = rows.map { it.grant.subuserId }

        val all = open()
        assertEquals(listOf(14L, 11L, 10L), grantees(all))
        assertEquals(listOf(11L, 10L), grantees(open(SubuserGrantFilter(holderDiscordId = 1L))))
        assertEquals(listOf(14L), grantees(open(SubuserGrantFilter(granteeDiscordId = 14L))))
        assertEquals(listOf(14L), grantees(open(SubuserGrantFilter(productId = kits))))
        assertEquals(emptyList(), grantees(open(SubuserGrantFilter(holderDiscordId = 1L, productId = kits))))
        assertEquals(listOf(2L, 1L, 1L), all.map { it.holderDiscordId })
        assertEquals(kits, all[0].productId)

        val firstPage = open(limit = 2)
        assertEquals(listOf(14L, 11L), grantees(firstPage))
        assertEquals(listOf(10L), grantees(open(before = firstPage.last().grant.id, limit = 2)))

        val sharedOn = read { fixture.grants.sharedOn(this, listOf(a), freshAfter, 50) }.map { it.subuserId }.sorted()
        assertEquals(sharedOn, grantees(open(SubuserGrantFilter(holderDiscordId = 1L))).sorted())
        assertEquals(mapOf(a to 2L, b to 1L), read { fixture.grants.countOpenByLicense(this, listOf(a, b), freshAfter) })
        assertEquals(emptyMap(), read { fixture.grants.countOpenByLicense(this, emptyList(), freshAfter) })
    }

    private fun create(type: PunishmentType, user: Long, product: Long? = null, duration: Duration? = null, actor: Actor = staff): Long =
        runBlocking {
            assertIs<PunishResult.Created>(punishments.create(actor, reason, PunishmentRequest(user, type, product, duration))).punishment.id
        }

    @Test
    fun `active punishments are exactly what the punish check treats as active`() {
        val crates = fixture.product("crates")
        create(PunishmentType.MUTE, 1L, duration = Duration.ofHours(1))
        val lapsed = create(PunishmentType.MUTE, 5L, duration = Duration.ofMinutes(30))
        val pardoned = create(PunishmentType.TICKET_BAN, 4L)
        val blacklist = create(PunishmentType.BLACKLIST, 2L)
        val suspend = create(PunishmentType.LICENSE_SUSPEND, 3L, product = crates)
        val warn = create(PunishmentType.WARN, 6L)
        runBlocking { punishments.pardon(staff, reason, pardoned) }
        clock.advance(Duration.ofMinutes(31))
        assertTrue(runBlocking { punishments.lapse(lapsed) })
        clock.advance(Duration.ofMinutes(30))

        val users = listOf(1L, 2L, 3L, 4L, 5L, 6L)
        val expected = read { users.flatMap { punishments.activeOf(this, it) } }.map { it.id }.sortedDescending()
        assertEquals(listOf(warn, suspend, blacklist), expected)
        assertEquals(expected, read { punishments.activePage(this, null, 50) }.map { it.punishment.id })
        val first = read { punishments.activePage(this, null, 2) }
        assertEquals(listOf(warn, suspend), first.map { it.punishment.id })
        assertEquals(listOf(blacklist), read { punishments.activePage(this, first.last().punishment.id, 2) }.map { it.punishment.id })
    }

    @Test
    fun `the reason and issuer come from the create entry, null when it is gone, and an erased member is unlinked`() {
        val human = create(PunishmentType.MUTE, 1L)
        val system = create(PunishmentType.WARN, 2L, actor = Actor.System("punishment-sweep"))
        val gone = create(PunishmentType.BLACKLIST, 3L)
        val erased = create(PunishmentType.TICKET_BAN, 4L)
        val goneSubject = assertNotNull(read { Subjects.existing(this, 3L) })
        runBlocking {
            database.transaction {
                AuditTable.deleteWhere {
                    (AuditTable.targetKind eq AuditTargetKind.USER.name) and (targetId eq goneSubject) and (action eq "punishment.create")
                }
            }
        }
        val privacy = ErasureService(database, clock)
        assertEquals(ErasureResult.ERASED, runBlocking { privacy.confirm(privacy.request(4L), staff.discordUserId, reviewed = true) })

        val listed = read { punishments.activePage(this, null, 50) }
        assertEquals(listOf(erased, gone, system, human), listed.map { it.punishment.id })
        assertNull(listed.single { it.punishment.id == erased }.memberId)
        assertEquals(1L, listed.single { it.punishment.id == human }.memberId)

        val issues = read { punishments.createEntries(this, listed) }
        assertEquals(
            mapOf(
                human to PunishmentIssue("because tests", staff),
                system to PunishmentIssue("because tests", Actor.System("punishment-sweep")),
                erased to PunishmentIssue("because tests", staff),
            ),
            issues,
        )
        assertNull(issues[gone])
        assertEquals(emptyMap(), read { punishments.createEntries(this, emptyList<ActivePunishment>()) })
    }

    private class Counter : StatementInterceptor {
        var statements = 0

        override fun beforeExecution(transaction: Transaction, context: StatementContext) {
            statements++
        }
    }

    private fun <T> counted(block: JdbcTransaction.() -> T): Pair<T, Int> {
        val counter = Counter()
        val result = read {
            registerInterceptor(counter)
            block()
        }
        return result to counter.statements
    }

    @Test
    fun `the statement count of a page does not grow with its rows`() {
        val product = fixture.product("crates")
        fun addPunishments(from: Long, to: Long) = (from until to).forEach { create(PunishmentType.WARN, it) }
        fun addLicenses(count: Int) = repeat(count) { fixture.license(product, 1L, null) }
        val freshAfter = now.minus(SubuserService.INVITE_LIFETIME)
        fun punishmentStatements() = counted {
            val rows = punishments.activePage(this, null, 50)
            punishments.createEntries(this, rows)
            rows.size
        }
        fun licenseStatements() = counted {
            val rows = fixture.licenses.page(this, LicenseFilter(), LicenseSort.NEWEST, null, 50, now)
            fixture.grants.countOpenByLicense(this, rows.map { it.id }, freshAfter)
            rows.size
        }
        addPunishments(100L, 103L)
        addLicenses(3)
        val (smallPunishments, smallPunishmentStatements) = punishmentStatements()
        val (smallLicenses, smallLicenseStatements) = licenseStatements()
        addPunishments(103L, 140L)
        addLicenses(37)
        val (bigPunishments, bigPunishmentStatements) = punishmentStatements()
        val (bigLicenses, bigLicenseStatements) = licenseStatements()
        assertEquals(3 to 40, smallPunishments to bigPunishments)
        assertEquals(3 to 40, smallLicenses to bigLicenses)
        assertEquals(smallPunishmentStatements, bigPunishmentStatements)
        assertEquals(smallLicenseStatements, bigLicenseStatements)
    }

    @Test
    fun `no page query scans a whole table`() {
        val f = matrix()
        fixture.subuser(f.all.getValue("lifetime").id, 10L, SubuserStatus.ACTIVE)
        fixture.subuser(f.all.getValue("lifetime").id, 11L, SubuserStatus.ENDED)
        create(PunishmentType.MUTE, 1L)
        val filters = listOf(
            LicenseFilter(),
            LicenseFilter(productId = f.crates),
            LicenseFilter(holderDiscordId = 1L),
            LicenseFilter(expiresBefore = now),
            LicenseFilter(state = LicenseState.ACTIVE),
            LicenseFilter(state = LicenseState.SUSPENDED),
            LicenseFilter(state = LicenseState.EXPIRED),
            LicenseFilter(state = LicenseState.REVOKED),
            LicenseFilter(productId = f.crates, holderDiscordId = 2L, state = LicenseState.EXPIRED, expiresBefore = now),
        )
        val licenseQueries = filters.flatMap { filter ->
            read {
                fixture.licenses.pageQueries(filter, LicenseSort.NEWEST, null, now) +
                    fixture.licenses.pageQueries(filter, LicenseSort.NEWEST, LicenseCursor.Newest(1_000_000L), now) +
                    fixture.licenses.pageQueries(filter, LicenseSort.EXPIRY, null, now) +
                    fixture.licenses.pageQueries(filter, LicenseSort.EXPIRY, LicenseCursor.Expiry(now, 3L), now) +
                    fixture.licenses.pageQueries(filter, LicenseSort.EXPIRY, LicenseCursor.Expiry(null, 3L), now)
            }
        }
        val grantFilters = listOf(
            SubuserGrantFilter(),
            SubuserGrantFilter(holderDiscordId = 1L),
            SubuserGrantFilter(granteeDiscordId = 10L),
            SubuserGrantFilter(productId = f.crates),
            SubuserGrantFilter(1L, 10L, f.crates),
        )
        val plans = read {
            exec("SET LOCAL enable_seqscan = off")
            val grantQueries = grantFilters.flatMap { listOf(fixture.grants.openPageQuery(it, null, now), fixture.grants.openPageQuery(it, 1_000_000L, now)) }
            val punishmentQueries = listOf(punishments.activePageQuery(null), punishments.activePageQuery(1_000_000L))
            (licenseQueries + grantQueries + punishmentQueries).map { plan(it) }
        }
        plans.forEach { text ->
            assertTrue(!Regex("Seq Scan on (licenses|subuser_grants|punishments)").containsMatchIn(text), text)
        }
    }

    private fun JdbcTransaction.plan(query: Query): String {
        val sql = query.prepareSQL(this, false)
        return exec("EXPLAIN $sql") { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }.orEmpty().joinToString("\n") + "\n-- $sql"
    }
}
