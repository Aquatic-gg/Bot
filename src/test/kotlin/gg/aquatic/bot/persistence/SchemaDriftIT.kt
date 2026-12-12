package gg.aquatic.bot.persistence

import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.SubjectTable
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.testing.SchemaDrift
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertTrue

@Tag("integration")
class SchemaDriftIT {
    private val allTables = listOf(SubjectTable, AuditTable)

    @Test
    fun `migrations produce the schema the Exposed tables declare`() {
        val database = PostgresTestDatabase.fresh(migrate = false)
        val registry = MigrationRegistry.build { sql(Migrations.LOCATION) }

        val report = SchemaDrift.check(database, registry, allTables)

        assertTrue(report.isClean, report.toString())
    }

    @org.junit.jupiter.api.TestFactory
    fun tmpDiagnose(): List<org.junit.jupiter.api.DynamicTest> {
        val database = PostgresTestDatabase.fresh(migrate = false)
        val registry = MigrationRegistry.build { sql(Migrations.LOCATION) }
        val report = SchemaDrift.check(database, registry, allTables)
        return report.toString().lines().filter { it.isNotBlank() }.map {
            org.junit.jupiter.api.DynamicTest.dynamicTest("DRIFT " + it.trim().take(200)) { error("x") }
        }
    }
}
