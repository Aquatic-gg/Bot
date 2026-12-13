package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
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
