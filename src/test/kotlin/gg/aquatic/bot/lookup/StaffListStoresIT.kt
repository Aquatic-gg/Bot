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
import org.jetbrains.exposed.v1.core.statements.StatementType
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
                exec("SET LOCAL bot.audit_purge = 'on'")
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
    fun `every staff list page is served by the index of its filter and sort, never a walk of the whole table`() {
        val stamp = "TIMESTAMPTZ '$now'"
        val products = (1..40).map { fixture.product("prod-$it") }
        val failures = ArrayList<String>()
        read {
            exec(
                "INSERT INTO licenses (product_id, holder_discord_id, source, status, expires_at, staff_suspended) " +
                    "SELECT CASE WHEN i % 1000 = 3 THEN ${products[3]} ELSE (ARRAY[${(products - products[3]).joinToString()}])[1 + i % ${products.size - 1}] END, i % 5000, 'MANUAL', " +
                    "CASE WHEN i % 50 = 0 THEN 'REVOKED' ELSE 'ACTIVE' END, " +
                    "CASE WHEN i % 5 = 0 THEN NULL WHEN i % 40 = 2 THEN $stamp - (i % 900 + 1) * INTERVAL '1 day' " +
                    "ELSE $stamp + (i % 900 + 1) * INTERVAL '1 day' END, i % 100 = 1 FROM generate_series(1, 30000) i",
            )
            exec(
                "INSERT INTO subuser_grants (license_id, subuser_discord_id, status, invited_at, ended_at, end_kind) " +
                    "SELECT id, 100000 + id, CASE WHEN id % 20 = 0 THEN 'ACTIVE' WHEN id % 20 = 1 THEN 'PENDING' ELSE 'ENDED' END, $stamp - INTERVAL '1 hour', " +
                    "CASE WHEN id % 20 > 1 THEN $stamp END, CASE WHEN id % 20 > 1 THEN 'REMOVED' END FROM licenses",
            )
            exec(
                "INSERT INTO punishments (user_discord_id, type, created_at, ended_at, end_kind) " +
                    "SELECT i, 'WARN', $stamp, CASE WHEN i % 50 > 0 THEN $stamp END, CASE WHEN i % 50 > 0 THEN 'LAPSED' END FROM generate_series(1, 30000) i",
            )
            exec("ANALYZE licenses")
            exec("ANALYZE subuser_grants")
            exec("ANALYZE punishments")

            fun newestOf(table: String) = checkNotNull(exec("SELECT max(id) FROM $table") { rs -> rs.next(); rs.getLong(1) }) - 5_000L
            val licenseCursor = newestOf("licenses")
            val grantCursor = newestOf("subuser_grants")
            val punishmentCursor = newestOf("punishments")
            val licenses = fixture.licenses
            val product = products[3]
            fun case(label: String, query: Query, vararg indexes: String) {
                val text = plan(query.limit(50))
                val walksKey = Regex("""using (licenses|subuser_grants|punishments)_pkey on \w+( \w+)?\s*\n(?!\s*Index Cond: \(id = )""").containsMatchIn(text)
                val unfit = Regex("Seq Scan on (licenses|subuser_grants|punishments)").containsMatchIn(text) || (walksKey && "_pkey" !in indexes.joinToString())
                if (unfit || indexes.none { it in text }) failures += "$label, expected ${indexes.joinToString(" or ")}\n$text"
            }
            fun licensePages(label: String, filter: LicenseFilter, newest: Array<String>, expiry: Array<String>, nulls: Array<String> = newest, startsAtNow: Boolean = false) {
                case("$label newest", licenses.pageQueries(filter, LicenseSort.NEWEST, null, now).single(), *newest)
                case("$label newest after a cursor", licenses.pageQueries(filter, LicenseSort.NEWEST, LicenseCursor.Newest(licenseCursor), now).single(), *newest)
                val first = licenses.pageQueries(filter, LicenseSort.EXPIRY, null, now)
                case("$label expiry, dated", first.first(), *expiry)
                if (startsAtNow) {
                    val text = plan(first.first().limit(50))
                    if (!Regex("""Index Cond:[^\n]*expires_at > """).containsMatchIn(text)) failures += "$label expiry, dated, expected the walk to start at now\n$text"
                }
                case("$label expiry, undated", first.last(), *nulls)
                val after = licenses.pageQueries(filter, LicenseSort.EXPIRY, LicenseCursor.Expiry(now.plus(Duration.ofDays(30)), 3L), now)
                case("$label expiry after a dated cursor", after.first(), *expiry)
            }
            licensePages("no filter", LicenseFilter(), arrayOf("licenses_pkey"), arrayOf("licenses_expiry_order"), arrayOf("licenses_pkey"))
            licensePages("product", LicenseFilter(productId = product), arrayOf("licenses_product"), arrayOf("licenses_product"))
            licensePages("holder", LicenseFilter(holderDiscordId = 7L), arrayOf("licenses_holder"), arrayOf("licenses_holder"))
            licensePages("active", LicenseFilter(state = LicenseState.ACTIVE), arrayOf("licenses_live_newest"), arrayOf("licenses_expiry_order", "licenses_expiry"), arrayOf("licenses_live_newest"), startsAtNow = true)
            licensePages("suspended", LicenseFilter(state = LicenseState.SUSPENDED), arrayOf("licenses_suspended_newest"), arrayOf("licenses_suspended_newest"))
            licensePages("expired", LicenseFilter(state = LicenseState.EXPIRED), arrayOf("licenses_dated_newest"), arrayOf("licenses_expiry_order", "licenses_expiry"), arrayOf("licenses_expiry_order", "licenses_expiry"))
            licensePages("revoked", LicenseFilter(state = LicenseState.REVOKED), arrayOf("licenses_closed_newest"), arrayOf("licenses_closed_newest"))
            licensePages("holder and suspended", LicenseFilter(holderDiscordId = 101L, state = LicenseState.SUSPENDED), arrayOf("licenses_holder", "licenses_suspended_newest"), arrayOf("licenses_holder", "licenses_suspended_newest"))
            licensePages("product and expired", LicenseFilter(productId = product, state = LicenseState.EXPIRED), arrayOf("licenses_product", "licenses_dated_newest"), arrayOf("licenses_product", "licenses_expiry_order", "licenses_expiry"))

            val grants = fixture.grants
            val freshAfter = now.minus(SubuserService.INVITE_LIFETIME)
            for ((label, filter, expected) in listOf(
                Triple("grants, no filter", SubuserGrantFilter(), arrayOf("subuser_grants_open_newest")),
                Triple("grants, holder", SubuserGrantFilter(holderDiscordId = 7L), arrayOf("licenses_holder")),
                Triple("grants, grantee", SubuserGrantFilter(granteeDiscordId = 100_020L), arrayOf("subuser_grants_subuser")),
                Triple("grants, product", SubuserGrantFilter(productId = product), arrayOf("licenses_product", "subuser_grants_open_newest")),
            )) {
                case(label, grants.openPageQuery(filter, null, freshAfter), *expected)
                case("$label after a cursor", grants.openPageQuery(filter, grantCursor, freshAfter), *expected)
            }
            case("active punishments", punishments.activePageQuery(null), "punishments_open_newest")
            case("active punishments after a cursor", punishments.activePageQuery(punishmentCursor), "punishments_open_newest")
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n\n"))
    }

    private fun JdbcTransaction.plan(query: Query): String {
        val sql = query.prepareSQL(this, false)
        return exec("EXPLAIN (COSTS OFF) $sql", explicitStatementType = StatementType.SELECT) { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }.orEmpty().joinToString("\n") + "\n-- $sql"
    }
}
