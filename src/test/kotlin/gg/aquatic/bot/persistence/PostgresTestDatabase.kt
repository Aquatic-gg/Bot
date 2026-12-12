package gg.aquatic.bot.persistence

import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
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
        val name = "it_${counter.incrementAndGet()}"
        DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { connection ->
            connection.createStatement().use { it.execute("CREATE DATABASE $name") }
        }
        val url = "jdbc:postgresql://${container.host}:${container.firstMappedPort}/$name"
        val database = ExposedDatabase.connect(url, user = container.username, password = container.password)
        if (migrate) Migrations.migrate(database)
        return database
    }
}
