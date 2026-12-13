package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@Tag("integration")
class AuditRetentionIT {
    private val database = PostgresTestDatabase.fresh()

    private fun insertEntry(ageDays: Long, reasonText: String) = transaction(database) {
        AuditTable.insert {
            it[occurredAt] = OffsetDateTime.now().minusDays(ageDays)
            it[actorKind] = "SYSTEM"
            it[actorSource] = "test"
            it[action] = "product.create"
            it[targetKind] = "PRODUCT"
            it[targetId] = 1L
            it[reason] = reasonText
        }
    }

    private fun purge(keepDays: Int): Long = transaction(database) {
        exec("SELECT audit_log_purge($keepDays)") { rs -> rs.next(); rs.getLong(1) } ?: error("no result")
    }

    private fun reasons() = transaction(database) { AuditTable.selectAll().map { it[AuditTable.reason] } }

    @Test
    fun `purge removes only entries older than the horizon`() {
        insertEntry(40, "forty days old")
        insertEntry(1, "one day old")

        assertEquals(1L, purge(30))

        assertEquals(listOf("one day old"), reasons())
    }

    @Test
    fun `a horizon below thirty days is refused and nothing is removed`() {
        insertEntry(40, "forty days old")

        assertFailsWith<ExposedSQLException> { purge(29) }

        assertEquals(listOf("forty days old"), reasons())
    }

    @Test
    fun `the retention job purges with its configured horizon`() {
        val service = PostgresTestDatabase.startedService()
        runBlocking {
            service.transaction {
                for ((age, text) in listOf(40L to "forty days old", 10L to "ten days old")) {
                    AuditTable.insert {
                        it[occurredAt] = OffsetDateTime.now().minusDays(age)
                        it[actorKind] = "SYSTEM"
                        it[actorSource] = "test"
                        it[action] = "product.create"
                        it[targetKind] = "PRODUCT"
                        it[targetId] = 1L
                        it[reason] = text
                    }
                }
            }

            AuditRetentionJob(service, 30).run()

            assertEquals(listOf("ten days old"), service.transaction { AuditTable.selectAll().map { it[AuditTable.reason] } })
        }
    }

    @Test
    fun `a plain delete still fails after a purge ran`() {
        insertEntry(1, "one day old")
        purge(30)

        assertFailsWith<ExposedSQLException> { transaction(database) { exec("DELETE FROM audit_log") } }

        assertEquals(listOf("one day old"), reasons())
    }
}
