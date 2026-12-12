package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@Tag("integration")
class AuditedTransactionsIT {
    private val database: Database = PostgresTestDatabase.startedService()
    private val audited = AuditedTransactions(database)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))
    private val action = AuditAction("thing.create")
    private val target = AuditTarget(AuditTargetKind.PRODUCT, 1L)

    init {
        runBlocking { database.transaction { exec("CREATE TABLE things (id INT PRIMARY KEY)") } }
    }

    private fun count(table: String): Long = runBlocking {
        database.transaction { exec("SELECT count(*) FROM $table") { it.next(); it.getLong(1) } ?: error("no count") }
    }

    private fun AuditScope.insertThing(id: Int) = tx.exec("INSERT INTO things VALUES ($id)")

    @Test
    fun `change and its audit entry commit together`() = runBlocking {
        audited.write(staff, reason) { scope ->
            scope.insertThing(1)
            scope.record(action, target, after = Snapshot(mapOf("id" to "1")))
        }

        assertEquals(1L, count("things"))
        assertEquals(1L, count("audit_log"))
    }

    @Test
    fun `a failing block leaves neither the change nor an entry`() = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            audited.write(staff, reason) { scope ->
                scope.insertThing(1)
                scope.record(action, target)
                throw IllegalArgumentException("domain failure")
            }
        }

        assertEquals(0L, count("things"))
        assertEquals(0L, count("audit_log"))
    }

    @Test
    fun `a rejected audit insert rolls the change back`() = runBlocking {
        val tooShort = Reason("ab")

        assertFailsWith<ExposedSQLException> {
            audited.write(staff, tooShort) { scope ->
                scope.insertThing(1)
                scope.record(action, target)
            }
        }

        assertEquals(0L, count("things"))
        assertEquals(0L, count("audit_log"))
    }

    @Test
    fun `a block that records nothing is rolled back`() = runBlocking {
        val failure = assertFailsWith<IllegalStateException> {
            audited.write(staff, reason) { scope -> scope.insertThing(1) }
        }

        assertEquals("A write by Staff(discordUserId=111) recorded no audit entry", failure.message)
        assertEquals(0L, count("things"))
        assertEquals(0L, count("audit_log"))
    }
}
