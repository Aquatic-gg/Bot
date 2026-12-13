package gg.aquatic.bot.audit

import gg.aquatic.bot.persistence.PostgresTestDatabase
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Tag("integration")
class AuditAppendOnlyIT {
    private val database = PostgresTestDatabase.fresh()

    private fun insertEntry() = transaction(database) {
        AuditTable.insert {
            it[actorKind] = "SYSTEM"
            it[actorSource] = "test"
            it[action] = "product.create"
            it[targetKind] = "PRODUCT"
            it[targetId] = 1L
            it[reason] = "seed entry"
        }
    }

    private fun rowCount() = transaction(database) { AuditTable.selectAll().count() }

    @Test
    fun `update of an audit row is refused and the row is unchanged`() {
        insertEntry()

        val failure = assertFailsWith<ExposedSQLException> {
            transaction(database) { exec("UPDATE audit_log SET reason = 'rewritten history'") }
        }

        assertTrue("append-only" in failure.message.orEmpty(), failure.message)
        assertEquals("seed entry", transaction(database) { AuditTable.selectAll().single()[AuditTable.reason] })
    }

    @Test
    fun `delete of an audit row is refused and the row stays`() {
        insertEntry()

        assertFailsWith<ExposedSQLException> { transaction(database) { exec("DELETE FROM audit_log") } }

        assertEquals(1L, rowCount())
    }

    @Test
    fun `truncate of the audit table is refused and the row stays`() {
        insertEntry()

        assertFailsWith<ExposedSQLException> { transaction(database) { exec("TRUNCATE audit_log") } }

        assertEquals(1L, rowCount())
    }

    @Test
    fun `an actor that is neither a subject nor a source is refused`() {
        assertFailsWith<ExposedSQLException> {
            transaction(database) {
                AuditTable.insert {
                    it[actorKind] = "SYSTEM"
                    it[action] = "product.create"
                    it[targetKind] = "PRODUCT"
                    it[targetId] = 1L
                    it[reason] = "no actor at all"
                }
            }
        }

        assertEquals(0L, rowCount())
    }
}
