package gg.aquatic.bot.persistence

import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import io.github.mrlarkyy.exposedshift.exposed.runner.ShiftResult
import org.jetbrains.exposed.v1.jdbc.Database

/** Applies the SQL files of `db/migration` through exposed-shift, which also refuses a database newer than this build. */
object Migrations {
    const val LOCATION = "db/migration"

    fun migrate(database: Database): ShiftResult {
        val registry = MigrationRegistry.build { sql(LOCATION) }
        return Shift.configure(database, registry).migrate()
    }
}
