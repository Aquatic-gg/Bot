package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class AuditLogIT {
    private val database = PostgresTestDatabase.startedService()
    private val audited = AuditedTransactions(database)
    private val log = AuditLog(database)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun write(
        target: AuditTarget,
        actor: Actor = staff,
        action: String = "thing.update",
        affected: Long? = null,
        before: Snapshot? = null,
        after: Snapshot? = null,
    ) = runBlocking { audited.write(actor, reason) { it.record(AuditAction(action), target, before, after, affected) } }

    private fun subjectCount(): Long = runBlocking {
        database.transaction { exec("SELECT count(*) FROM subjects") { it.next(); it.getLong(1) } ?: error("no count") }
    }

    @Test
    fun `history lists one target oldest first and leaves other targets out`() = runBlocking {
        val product = AuditTarget(AuditTargetKind.PRODUCT, 7L)
        write(product, action = "product.create")
        write(AuditTarget(AuditTargetKind.PRODUCT, 8L), action = "product.create")
        write(product, actor = Actor.System("license:expiry"), action = "product.update")
        write(AuditTarget(AuditTargetKind.LICENSE, 7L), action = "license.create")
        write(product, action = "product.archive")

        val history = log.history(product)

        assertEquals(listOf("product.create", "product.update", "product.archive"), history.map { it.action.value })
        assertEquals(listOf(staff, Actor.System("license:expiry"), staff), history.map { it.actor })
        assertEquals(history.map { it.id }.sorted(), history.map { it.id })
        assertTrue(history.all { it.target == product && it.reason == "because tests" })
    }

    @Test
    fun `history keeps the newest entries when over the limit`() = runBlocking {
        val product = AuditTarget(AuditTargetKind.PRODUCT, 7L)
        repeat(5) { write(product, action = "product.update", after = Snapshot(mapOf("n" to "$it"))) }

        val history = log.history(product, limit = 2)

        assertEquals(listOf("3", "4"), history.map { it.after?.values?.get("n") })
    }

    @Test
    fun `a page counts the older entries that did not fit and the user page counts too`() = runBlocking {
        val product = AuditTarget(AuditTargetKind.PRODUCT, 7L)
        repeat(5) { write(product, action = "product.update") }
        write(AuditTarget(AuditTargetKind.PRODUCT, 8L))
        repeat(3) { write(AuditTarget(AuditTargetKind.LICENSE, 1L + it), affected = 555L) }

        val page = log.page(product, limit = 2)
        val all = log.page(product, limit = 5)
        val user = log.pageOfUser(555L, limit = 1)

        assertEquals(2, page.entries.size)
        assertEquals(3L, page.older)
        assertEquals(0L, all.older)
        assertEquals(1, user.entries.size)
        assertEquals(2L, user.older)
        assertEquals(0L, log.pageOfUser(424242L).older)
    }

    @Test
    fun `snapshots come back as written`() = runBlocking {
        val product = AuditTarget(AuditTargetKind.PRODUCT, 7L)
        write(product, before = Snapshot(mapOf("name" to "Old", "role" to null)), after = Snapshot(mapOf("name" to "New", "role" to "5")))

        val entry = log.history(product).single()

        assertEquals(mapOf("name" to "Old", "role" to null), entry.before?.values)
        assertEquals(mapOf("name" to "New", "role" to "5"), entry.after?.values)
    }

    @Test
    fun `user history includes entries about the user's subject and entries affecting them`() = runBlocking {
        val user = 555L
        write(AuditTarget(AuditTargetKind.LICENSE, 1L), action = "license.create", affected = user)
        write(AuditTarget(AuditTargetKind.LICENSE, 2L), action = "license.create", affected = 999L)
        write(AuditTarget(AuditTargetKind.LICENSE, 3L), action = "license.revoke", affected = user)
        val subjectId = runBlocking {
            database.transaction { exec("SELECT id FROM subjects WHERE discord_user_id = $user") { it.next(); it.getLong(1) } ?: error("no subject") }
        }
        write(AuditTarget(AuditTargetKind.USER, subjectId), action = "user.note")
        write(AuditTarget(AuditTargetKind.USER, subjectId + 1000), action = "user.note")

        val history = log.historyOfUser(user)

        assertEquals(listOf("license.create", "license.revoke", "user.note"), history.map { it.action.value })
    }

    @Test
    fun `unknown user has no history and no subject is created`() = runBlocking {
        write(AuditTarget(AuditTargetKind.PRODUCT, 1L))
        val before = subjectCount()

        assertEquals(emptyList(), log.historyOfUser(424242L))
        assertEquals(before, subjectCount())
    }

    private fun subjectOf(user: Long): Long = runBlocking {
        database.transaction { exec("SELECT id FROM subjects WHERE discord_user_id = $user") { it.next(); it.getLong(1) } ?: error("no subject") }
    }

    @Test
    fun `search by member returns what the user page returns, newest first`() = runBlocking {
        val user = 555L
        write(AuditTarget(AuditTargetKind.LICENSE, 1L), action = "license.create", affected = user)
        write(AuditTarget(AuditTargetKind.LICENSE, 2L), action = "license.create", affected = 999L)
        write(AuditTarget(AuditTargetKind.LICENSE, 3L), action = "license.revoke", affected = user)
        write(AuditTarget(AuditTargetKind.USER, subjectOf(user)), action = "user.note")

        val slice = log.search(AuditFilter(userId = user), 50)

        assertEquals(log.pageOfUser(user).entries.map { it.id }.reversed(), slice.entries.map { it.id })
        assertEquals(listOf("user.note", "license.revoke", "license.create"), slice.entries.map { it.action.value })
        assertNull(slice.nextBefore)
        assertEquals(mapOf(subjectOf(user) to user), slice.targetUsers)
    }

    @Test
    fun `search by product and by actor each narrow to their own rows`() = runBlocking {
        val other = Actor.Staff(222L)
        write(AuditTarget(AuditTargetKind.PRODUCT, 7L), action = "product.create")
        write(AuditTarget(AuditTargetKind.PRODUCT, 8L), action = "product.create", actor = other)
        write(AuditTarget(AuditTargetKind.LICENSE, 7L), action = "license.create", actor = other)
        write(AuditTarget(AuditTargetKind.PRODUCT, 7L), action = "product.update", actor = other)

        assertEquals(listOf("product.update", "product.create"), log.search(AuditFilter(productId = 7L), 50).entries.map { it.action.value })
        assertEquals(
            listOf("product.update", "license.create", "product.create"),
            log.search(AuditFilter(actorId = 222L), 50).entries.map { it.action.value },
        )
        assertEquals(listOf("product.update"), log.search(AuditFilter(productId = 7L, actorId = 222L), 50).entries.map { it.action.value })
    }

    @Test
    fun `keyset pages walk every entry once with no gap and no duplicate, even when entries are appended between pages`() = runBlocking {
        val product = AuditTarget(AuditTargetKind.PRODUCT, 7L)
        repeat(5) { write(product, action = "product.update") }
        val all = log.search(AuditFilter(productId = 7L), 50).entries.map { it.id }

        val first = log.search(AuditFilter(productId = 7L), 2)
        write(product, action = "product.update")
        val second = log.search(AuditFilter(productId = 7L), 2, first.nextBefore)
        val third = log.search(AuditFilter(productId = 7L), 2, second.nextBefore)

        assertEquals(all, first.entries.map { it.id } + second.entries.map { it.id } + third.entries.map { it.id })
        assertEquals(first.entries.last().id, first.nextBefore)
        assertNull(third.nextBefore)
    }

    @Test
    fun `a page that ends exactly on the last entry has no next page`() = runBlocking {
        repeat(2) { write(AuditTarget(AuditTargetKind.PRODUCT, 7L)) }

        assertNull(log.search(AuditFilter(productId = 7L), 2).nextBefore)
    }

    @Test
    fun `search resolves product slugs and erased users, and refuses a page over fifty`() = runBlocking {
        val user = 555L
        database.transaction {
            exec("INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE')")
        }
        val productId = database.transaction { exec("SELECT id FROM products WHERE slug = 'crates'") { it.next(); it.getLong(1) } ?: error("no product") }
        write(AuditTarget(AuditTargetKind.PRODUCT, productId), action = "product.create")
        write(AuditTarget(AuditTargetKind.LICENSE, 1L), affected = user)
        write(AuditTarget(AuditTargetKind.USER, subjectOf(user)), action = "user.note")
        database.transaction { exec("UPDATE subjects SET discord_user_id = NULL WHERE discord_user_id = $user") }

        val bySubject = log.search(AuditFilter(actorId = 111L), 50)

        assertEquals(mapOf(productId to "crates"), bySubject.productSlugs)
        assertEquals(mapOf(subjectOf0(bySubject) to null), bySubject.targetUsers)
        assertFailsWith<IllegalArgumentException> { log.search(AuditFilter(actorId = 111L), 51) }
        assertFailsWith<IllegalArgumentException> { log.search(AuditFilter(actorId = 111L), 0) }
    }

    private fun subjectOf0(slice: AuditSlice): Long = slice.entries.single { it.target.kind == AuditTargetKind.USER }.target.id

    @Test
    fun `search for an unknown member or actor is empty and creates no subject, filters need one kind and not both member and product`() = runBlocking {
        write(AuditTarget(AuditTargetKind.PRODUCT, 1L))
        val before = subjectCount()

        assertEquals(AuditSlice.EMPTY, log.search(AuditFilter(userId = 424242L), 50))
        assertEquals(AuditSlice.EMPTY, log.search(AuditFilter(actorId = 424242L), 50))
        assertEquals(before, subjectCount())
        assertFailsWith<IllegalArgumentException> { AuditFilter() }
        assertFailsWith<IllegalArgumentException> { AuditFilter(userId = 1L, productId = 2L) }
    }

    @Test
    fun `an erased staff member leaves the actor empty but the entry stays`() = runBlocking {
        val product = AuditTarget(AuditTargetKind.PRODUCT, 7L)
        write(product)
        database.transaction { exec("UPDATE subjects SET discord_user_id = NULL") }

        val entry = log.history(product).single()

        assertNull(entry.actor)
        assertEquals("thing.update", entry.action.value)
    }
}
