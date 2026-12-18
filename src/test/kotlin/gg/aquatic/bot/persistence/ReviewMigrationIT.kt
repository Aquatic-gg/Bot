package gg.aquatic.bot.persistence

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.reviews.ReviewRecord
import gg.aquatic.bot.reviews.store.DatabaseReviewStore
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

@Tag("integration")
class ReviewMigrationIT {
    private fun registryBefore(directory: Path): MigrationRegistry {
        val location = directory.resolve(Migrations.LOCATION)
        Files.createDirectories(location)
        val bundled = File(checkNotNull(javaClass.classLoader.getResource(Migrations.LOCATION)).toURI())
        val older = checkNotNull(bundled.list()).filter { name ->
            Regex("""V(\d+)__.+\.sql""").matchEntire(name)?.groupValues?.get(1)?.toInt()?.let { it < REVIEWS_VERSION } == true
        }
        for (name in older) Files.copy(bundled.toPath().resolve(name), location.resolve(name))
        val loader = URLClassLoader(arrayOf(directory.toUri().toURL()), null)
        return MigrationRegistry.build { sql(Migrations.LOCATION, classLoader = loader) }
    }

    private fun count(connection: Connection, sql: String): Int =
        connection.createStatement().use { statement -> statement.executeQuery(sql).use { it.next(); it.getInt(1) } }

    @Test
    fun `the feed rows of a database before the reviews table become pending visible reviews that the next answer fills`() {
        val config = PostgresTestDatabase.freshConfig()
        val exposed = ExposedDatabase.connect(config.databaseUrl, user = config.databaseUser, password = config.databasePassword)
        val directory = Files.createTempDirectory("review-migration")
        try {
            Shift.configure(exposed, registryBefore(directory)).migrate()
            DriverManager.getConnection(config.databaseUrl, config.databaseUser, config.databasePassword).use { connection ->
                connection.createStatement().use {
                    it.execute("INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE')")
                    for ((ref, state) in listOf("1" to "SEEDED", "2" to "POSTED", "3" to "HIDDEN")) {
                        it.execute(
                            "INSERT INTO review_feed_entries (marketplace, review_ref, listing_ref, product_id, state) " +
                                "SELECT 'BUILTBYBIT', '$ref', '42', id, '$state' FROM products",
                        )
                    }
                }

                val database = PostgresTestDatabase.startedService(config)
                val store = DatabaseReviewStore(database)

                assertEquals(3, count(connection, "SELECT count(*) FROM reviews WHERE state = 'VISIBLE' AND origin = 'MARKETPLACE' AND body IS NULL"))
                assertEquals(0, runBlocking { store.publicPage(null, 50, null).reviews.size })

                val productId = connection.createStatement().use { s -> s.executeQuery("SELECT id FROM products").use { it.next(); it.getLong(1) } }
                val answer = listOf("1", "2", "3").map { ReviewRecord(it, 5, "Great $it", Instant.parse("2026-06-01T10:00:00Z"), false, null) }
                val outcome = runBlocking { store.record(Marketplace.BUILTBYBIT, ListingRef(productId, "42"), answer) }

                assertEquals(0, outcome.created)
                assertEquals(3, outcome.updated)
                assertEquals(3, count(connection, "SELECT count(*) FROM reviews"))
                assertEquals(3, runBlocking { store.publicPage(null, 50, null).reviews.size })
                connection.createStatement().use {
                    it.execute(
                        "INSERT INTO audit_log (actor_kind, actor_source, action, target_kind, target_id, reason) " +
                            "VALUES ('SYSTEM', 'test', 'review.hide', 'REVIEW', 1, 'seed row')",
                    )
                }
                assertEquals(1, count(connection, "SELECT count(*) FROM audit_log WHERE target_kind = 'REVIEW'"))
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val REVIEWS_VERSION = 26
    }
}
