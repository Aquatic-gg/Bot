package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.BotConfig
import kotlinx.coroutines.runBlocking
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

/**
 * One Postgres container per JVM, a fresh database per call. The audit table refuses TRUNCATE, so tests isolate by
 * database instead of by cleaning, and a container per test would run out of ports.
 */
internal object PostgresTestDatabase {
    private val counter = AtomicInteger()

    private val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer("postgres:18-alpine").also { it.start() }
    }

    fun fresh(migrate: Boolean = true): ExposedDatabase {
        val config = freshConfig()
        val database = ExposedDatabase.connect(config.databaseUrl, user = config.databaseUser, password = config.databasePassword)
        if (migrate) Migrations.migrate(database)
        return database
    }

    /** An empty database, not migrated; start a [Database] on it to get the service under test. */
    fun freshConfig(): BotConfig {
        val name = "it_${counter.incrementAndGet()}"
        DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { connection ->
            connection.createStatement().use { it.execute("CREATE DATABASE $name") }
        }
        return BotConfig(
            discordToken = "unused",
            guildId = 1L,
            databaseUrl = "jdbc:postgresql://${container.host}:${container.firstMappedPort}/$name",
            databaseUser = container.username,
            databasePassword = container.password,
            poolSize = 3,
        )
    }

    private val started = ConcurrentLinkedQueue<Database>()

    /** A started [Database] service on a fresh migrated database; its pool is closed when the test ends. */
    fun startedService(config: BotConfig = freshConfig()): Database {
        val database = Database(config)
        started.add(database)
        runBlocking { database.start() }
        return database
    }

    fun closeStarted() {
        while (true) {
            val database = started.poll() ?: return
            runBlocking { database.stop() }
        }
    }
}
