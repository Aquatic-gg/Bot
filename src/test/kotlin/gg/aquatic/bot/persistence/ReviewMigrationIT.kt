package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.BotConfig
import io.github.mrlarkyy.exposedshift.exposed.registry.MigrationRegistry
import io.github.mrlarkyy.exposedshift.exposed.runner.Shift
import org.junit.jupiter.api.Tag
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.jetbrains.exposed.v1.jdbc.Database as ExposedDatabase

@Tag("integration")
class ReviewMigrationIT {
    private fun registryBefore(directory: Path, version: Int): MigrationRegistry {
        val location = directory.resolve(Migrations.LOCATION)
        Files.createDirectories(location)
        val bundled = File(checkNotNull(javaClass.classLoader.getResource(Migrations.LOCATION)).toURI())
        val older = checkNotNull(bundled.list()).filter { name ->
            Regex("""V(\d+)__.+\.sql""").matchEntire(name)?.groupValues?.get(1)?.toInt()?.let { it < version } == true
        }
        for (name in older) Files.copy(bundled.toPath().resolve(name), location.resolve(name))
        val loader = URLClassLoader(arrayOf(directory.toUri().toURL()), null)
        return MigrationRegistry.build { sql(Migrations.LOCATION, classLoader = loader) }
    }

    /** A database migrated up to the version before [version]; [block] seeds it and then lets the build migrate the rest. */
    private fun before(version: Int, block: (BotConfig, Connection) -> Unit) {
        val config = PostgresTestDatabase.freshConfig()
        val exposed = ExposedDatabase.connect(config.databaseUrl, user = config.databaseUser, password = config.databasePassword)
        val directory = Files.createTempDirectory("review-migration")
        try {
            Shift.configure(exposed, registryBefore(directory, version)).migrate()
            DriverManager.getConnection(config.databaseUrl, config.databaseUser, config.databasePassword).use { block(config, it) }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun rows(connection: Connection, sql: String): List<List<String?>> =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { result ->
                val width = result.metaData.columnCount
                buildList {
                    while (result.next()) add((1..width).map { result.getString(it) })
                }
            }
        }

    private fun count(connection: Connection, sql: String): Int = checkNotNull(rows(connection, sql).single().single()).toInt()

    private fun execute(connection: Connection, vararg statements: String) {
        connection.createStatement().use { for (sql in statements) it.execute(sql) }
    }

    private fun hash(seed: Char) = seed.toString().repeat(64)

    private fun seedMixed(connection: Connection) = execute(
        connection,
        "INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE')",
        "INSERT INTO subjects (discord_user_id) VALUES (111)",
        "INSERT INTO reviews (origin, marketplace, review_ref, listing_ref, product_id, rating, body, author_name, reviewed_at, sort_at, " +
            "verified_buyer, state) SELECT 'MARKETPLACE', 'BUILTBYBIT', '1', '42', id, 5, 'Market visible', 'Buyer', " +
            "'2026-02-01T10:00:00Z', '2026-02-01T10:00:00Z', TRUE, 'VISIBLE' FROM products",
        "INSERT INTO reviews (origin, marketplace, review_ref, listing_ref, product_id, rating, body, sort_at, state) " +
            "SELECT 'MARKETPLACE', 'BUILTBYBIT', '2', '42', id, 3, 'Market hidden', '2026-02-02T10:00:00Z', 'HIDDEN' FROM products",
        "INSERT INTO reviews (origin, import_hash, rating, body, author_name, reviewed_at, sort_at) VALUES " +
            "('IMPORTED', '${hash('a')}', 4, 'Imported visible', 'Pat', '2026-03-01T10:00:00Z', '2026-03-01T10:00:00Z')",
        "INSERT INTO reviews (origin, import_hash, rating, body, author_name, sort_at, state, moderated_at, moderated_by, moderation_reason) " +
            "SELECT 'IMPORTED', '${hash('b')}', 2, 'Imported hidden', 'Sam', '2026-03-02T10:00:00Z', 'HIDDEN', " +
            "'2026-03-03T10:00:00Z', id, 'spam' FROM subjects",
        "INSERT INTO reviews (origin, import_hash, sort_at, state, moderated_at, moderated_by, moderation_reason) " +
            "SELECT 'IMPORTED', '${hash('c')}', '2026-03-04T10:00:00Z', 'DELETED', '2026-03-05T10:00:00Z', id, 'gone' FROM subjects",
        "INSERT INTO audit_log (actor_kind, actor_source, action, target_kind, target_id, reason) " +
            "SELECT 'SYSTEM', 'test', 'review.hide', 'REVIEW', id, 'seed row' FROM reviews",
    )

    @Test
    fun `the feed rows of a database before the reviews table become pending visible reviews until the cleanup of V30`() {
        val config = PostgresTestDatabase.freshConfig()
        val exposed = ExposedDatabase.connect(config.databaseUrl, user = config.databaseUser, password = config.databasePassword)
        val first = Files.createTempDirectory("review-migration")
        val second = Files.createTempDirectory("review-migration")
        try {
            Shift.configure(exposed, registryBefore(first, 26)).migrate()
            DriverManager.getConnection(config.databaseUrl, config.databaseUser, config.databasePassword).use { connection ->
                execute(connection, "INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE')")
                for ((ref, state) in listOf("1" to "SEEDED", "2" to "POSTED", "3" to "HIDDEN")) {
                    execute(
                        connection,
                        "INSERT INTO review_feed_entries (marketplace, review_ref, listing_ref, product_id, state) " +
                            "SELECT 'BUILTBYBIT', '$ref', '42', id, '$state' FROM products",
                    )
                }

                Shift.configure(exposed, registryBefore(second, 30)).migrate()

                assertEquals(3, count(connection, "SELECT count(*) FROM reviews WHERE state = 'VISIBLE' AND origin = 'MARKETPLACE' AND body IS NULL"))

                PostgresTestDatabase.startedService(config)

                assertEquals(0, count(connection, "SELECT count(*) FROM reviews"))
            }
        } finally {
            first.toFile().deleteRecursively()
            second.toFile().deleteRecursively()
        }
    }

    @Test
    fun `V30 removes marketplace reviews and keeps imported ones with state, moderation and hash`() {
        before(30) { config, connection ->
            seedMixed(connection)
            PostgresTestDatabase.startedService(config)

            val kept = rows(
                connection,
                "SELECT id, import_hash, state, rating, body, author_name, (moderated_by IS NOT NULL)::text, moderation_reason " +
                    "FROM reviews ORDER BY id",
            )
            assertEquals(
                listOf(
                    listOf("3", hash('a'), "VISIBLE", "4", "Imported visible", "Pat", "false", null),
                    listOf("4", hash('b'), "HIDDEN", "2", "Imported hidden", "Sam", "true", "spam"),
                    listOf("5", hash('c'), "DELETED", null, null, null, "true", "gone"),
                ),
                kept,
            )
        }
    }

    @Test
    fun `V30 keeps every audit_log REVIEW row`() {
        before(30) { config, connection ->
            seedMixed(connection)
            val before = rows(connection, "SELECT id, target_id FROM audit_log WHERE target_kind = 'REVIEW' ORDER BY id")
            assertEquals(5, before.size)

            PostgresTestDatabase.startedService(config)

            assertEquals(before, rows(connection, "SELECT id, target_id FROM audit_log WHERE target_kind = 'REVIEW' ORDER BY id"))
        }
    }

    @Test
    fun `after V30 the reviews table has no marketplace columns, constraints or product index and import_hash is not null`() {
        before(30) { config, connection ->
            PostgresTestDatabase.startedService(config)

            val columns = rows(connection, "SELECT column_name FROM information_schema.columns WHERE table_name = 'reviews'").map { it.single() }
            for (removed in listOf("origin", "marketplace", "review_ref", "listing_ref", "product_id", "source_url", "verified_buyer", "delisted_at")) {
                assertTrue(removed !in columns, "column $removed is still there: $columns")
            }
            val constraints = rows(connection, "SELECT conname FROM pg_constraint WHERE conrelid = 'reviews'::regclass").map { it.single() }
            for (removed in listOf(
                "reviews_origin", "reviews_origin_shape", "reviews_marketplace", "reviews_marketplace_ref",
                "reviews_imported_has_body", "fk_reviews_product_id__id",
            )) {
                assertTrue(removed !in constraints, "constraint $removed is still there: $constraints")
            }
            val indexes = rows(connection, "SELECT indexname FROM pg_indexes WHERE tablename = 'reviews'").map { it.single() }
            assertTrue("reviews_product_state_sort" !in indexes, "product index is still there: $indexes")
            assertEquals(
                "NO",
                rows(connection, "SELECT is_nullable FROM information_schema.columns WHERE table_name = 'reviews' AND column_name = 'import_hash'")
                    .single().single(),
            )
        }
    }

    @Test
    fun `after V30 a deleted review cannot hold content and a visible one needs a body`() {
        before(30) { config, connection ->
            seedMixed(connection)
            PostgresTestDatabase.startedService(config)

            assertFailsWith<SQLException> { execute(connection, "UPDATE reviews SET body = 'back' WHERE state = 'DELETED'") }
            assertFailsWith<SQLException> {
                execute(connection, "INSERT INTO reviews (import_hash, sort_at, state) VALUES ('${hash('x')}', now(), 'VISIBLE')")
            }
        }
    }

    @Test
    fun `V30 rehashes an imported review that carried a product so its repeat upload is a no-op`() {
        before(30) { config, connection ->
            execute(
                connection,
                "INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE')",
                "INSERT INTO reviews (origin, import_hash, product_id, source_url, rating, body, author_name, reviewed_at, sort_at) " +
                    "SELECT 'IMPORTED', '${hash('a')}', id, 'https://example.com/r/1', 5, 'Great', 'Ann', " +
                    "'2026-01-31T00:00:00Z', '2026-01-31T00:00:00Z' FROM products",
                "INSERT INTO reviews (origin, import_hash, product_id, rating, body, author_name, reviewed_at, sort_at) " +
                    "SELECT 'IMPORTED', '${hash('b')}', id, 5, 'Great', 'Ann', " +
                    "'2026-01-31T10:00:00.123456Z', '2026-01-31T10:00:00.123456Z' FROM products",
                "INSERT INTO reviews (origin, import_hash, product_id, rating, body, author_name, reviewed_at, sort_at) " +
                    "SELECT 'IMPORTED', '${hash('c')}', id, 5, 'Great', 'Ann', " +
                    "'2026-01-31T10:00:00.120Z', '2026-01-31T10:00:00.120Z' FROM products",
                "INSERT INTO reviews (origin, import_hash, source_url, body, author_name, sort_at) VALUES " +
                    "('IMPORTED', '${hash('d')}', 'https://example.com/r/2', 'Great', 'Ann', '1970-01-01T00:00:00Z')",
            )

            PostgresTestDatabase.startedService(config)

            assertEquals(
                listOf(
                    "d8adaa15b4cec5a236d6eb4121f896881b71d50c6f0c93db5a58662d0f9592d2",
                    "d381c4ccc851095ba7736c5172c31a5032c06eb71c55b5ad7914c994d29fe0ae",
                    "9213cb4a88217bd9171ef8a1aa35d65b3f88c160429452476ba69d7783d721cc",
                    "c18d081854974f56d5ef4e699ab6eb1a7dc6c4aa05318e9b5f648cee8a0e23f8",
                ),
                rows(connection, "SELECT import_hash FROM reviews ORDER BY id").map { it.single() },
            )
        }
    }

    @Test
    fun `V30 keeps a feed entry removed for a hidden or deleted review from being posted again`() {
        before(30) { config, connection ->
            execute(connection, "INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE')")
            for ((ref, reviewState) in listOf("1" to "HIDDEN", "2" to "DELETED", "3" to "VISIBLE", "4" to null)) {
                execute(
                    connection,
                    "INSERT INTO review_feed_entries (marketplace, review_ref, listing_ref, product_id, state) " +
                        "SELECT 'BUILTBYBIT', '$ref', '42', id, 'REMOVED' FROM products",
                )
                if (reviewState != null) {
                    execute(
                        connection,
                        "INSERT INTO reviews (origin, marketplace, review_ref, listing_ref, product_id, sort_at, state) " +
                            "SELECT 'MARKETPLACE', 'BUILTBYBIT', '$ref', '42', id, now(), '$reviewState' FROM products",
                    )
                }
            }
            execute(
                connection,
                "INSERT INTO review_feed_entries (marketplace, review_ref, listing_ref, product_id, state) " +
                    "SELECT 'BUILTBYBIT', '5', '42', id, 'POSTED' FROM products",
                "INSERT INTO reviews (origin, marketplace, review_ref, listing_ref, product_id, sort_at, state) " +
                    "SELECT 'MARKETPLACE', 'BUILTBYBIT', '5', '42', id, now(), 'HIDDEN' FROM products",
            )
            for ((ref, entryState, reviewState) in listOf(
                Triple("6", "PENDING", "HIDDEN"),
                Triple("7", "FAILED", "DELETED"),
                Triple("8", "PENDING", "VISIBLE"),
                Triple("9", "FAILED", "VISIBLE"),
            )) {
                execute(
                    connection,
                    "INSERT INTO review_feed_entries (marketplace, review_ref, listing_ref, product_id, state) " +
                        "SELECT 'BUILTBYBIT', '$ref', '42', id, '$entryState' FROM products",
                    "INSERT INTO reviews (origin, marketplace, review_ref, listing_ref, product_id, sort_at, state) " +
                        "SELECT 'MARKETPLACE', 'BUILTBYBIT', '$ref', '42', id, now(), '$reviewState' FROM products",
                )
            }
            // the same ref on another marketplace: a hidden review of BUILTBYBIT must not touch it
            execute(
                connection,
                "INSERT INTO review_feed_entries (marketplace, review_ref, listing_ref, product_id, state) " +
                    "SELECT 'SPIGOTMC', '1', '42', id, 'REMOVED' FROM products",
            )

            PostgresTestDatabase.startedService(config)

            assertEquals(
                listOf(
                    Triple("BUILTBYBIT", "1", "HIDDEN"),
                    Triple("BUILTBYBIT", "2", "HIDDEN"),
                    Triple("BUILTBYBIT", "3", "REMOVED"),
                    Triple("BUILTBYBIT", "4", "REMOVED"),
                    Triple("BUILTBYBIT", "5", "POSTED"),
                    Triple("BUILTBYBIT", "6", "HIDDEN"),
                    Triple("BUILTBYBIT", "7", "HIDDEN"),
                    Triple("BUILTBYBIT", "8", "PENDING"),
                    Triple("BUILTBYBIT", "9", "FAILED"),
                    Triple("SPIGOTMC", "1", "REMOVED"),
                ),
                rows(connection, "SELECT marketplace, review_ref, state FROM review_feed_entries ORDER BY marketplace, review_ref")
                    .map { Triple(it[0]!!, it[1]!!, it[2]!!) },
            )
        }
    }

    @Test
    fun `V30 hides a visible imported review of an archived product and leaves the rest`() {
        before(30) { config, connection ->
            execute(
                connection,
                "INSERT INTO products (slug, name, status) VALUES ('old', 'Old', 'ARCHIVED'), ('crates', 'Crates', 'ACTIVE')",
                "INSERT INTO reviews (origin, import_hash, product_id, rating, body, author_name, sort_at) " +
                    "SELECT 'IMPORTED', '${hash('a')}', id, 5, 'Archived visible', 'Ann', now() FROM products WHERE slug = 'old'",
                "INSERT INTO reviews (origin, import_hash, product_id, rating, body, author_name, sort_at) " +
                    "SELECT 'IMPORTED', '${hash('b')}', id, 5, 'Active visible', 'Bob', now() FROM products WHERE slug = 'crates'",
                "INSERT INTO reviews (origin, import_hash, product_id, sort_at, state) " +
                    "SELECT 'IMPORTED', '${hash('c')}', id, now(), 'DELETED' FROM products WHERE slug = 'old'",
                "INSERT INTO subjects (discord_user_id) VALUES (111)",
                "INSERT INTO reviews (origin, import_hash, product_id, rating, body, author_name, sort_at, state, moderated_at, moderated_by, " +
                    "moderation_reason) SELECT 'IMPORTED', '${hash('d')}', p.id, 4, 'Archived hidden by staff', 'Dee', now(), 'HIDDEN', " +
                    "'2026-03-03T10:00:00Z', s.id, 'spam' FROM products p, subjects s WHERE p.slug = 'old'",
            )

            PostgresTestDatabase.startedService(config)

            assertEquals(
                listOf(
                    listOf("HIDDEN", "true", "product archived before V30", null),
                    listOf("VISIBLE", "false", null, null),
                    listOf("DELETED", "false", null, null),
                    listOf("HIDDEN", "true", "spam", "2026-03-03 10:00:00+00"),
                ),
                rows(
                    connection,
                    "SELECT state, (moderated_at IS NOT NULL)::text, moderation_reason, " +
                        "CASE WHEN moderation_reason = 'spam' THEN to_char(moderated_at AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS+00') END " +
                        "FROM reviews ORDER BY id",
                ),
            )
        }
    }

    @Test
    fun `V30 keeps the old hash of a review whose new hash a product-less twin already holds`() {
        before(30) { config, connection ->
            execute(
                connection,
                "INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE')",
                "INSERT INTO reviews (origin, import_hash, rating, body, author_name, reviewed_at, sort_at) VALUES " +
                    "('IMPORTED', 'd8adaa15b4cec5a236d6eb4121f896881b71d50c6f0c93db5a58662d0f9592d2', 5, 'Great', 'Ann', " +
                    "'2026-01-31T00:00:00Z', '2026-01-31T00:00:00Z')",
                "INSERT INTO reviews (origin, import_hash, product_id, rating, body, author_name, reviewed_at, sort_at) " +
                    "SELECT 'IMPORTED', '${hash('b')}', id, 5, 'Great', 'Ann', '2026-01-31T00:00:00Z', '2026-01-31T00:00:00Z' FROM products",
            )

            PostgresTestDatabase.startedService(config)

            assertEquals(
                listOf("d8adaa15b4cec5a236d6eb4121f896881b71d50c6f0c93db5a58662d0f9592d2", hash('b')),
                rows(connection, "SELECT import_hash FROM reviews ORDER BY id").map { it.single() },
            )
        }
    }

    @Test
    fun `V30 leaves the hash of an imported review that collides with another`() {
        before(30) { config, connection ->
            execute(
                connection,
                "INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE'), ('keys', 'Keys', 'ACTIVE')",
                "INSERT INTO reviews (origin, import_hash, product_id, rating, body, author_name, reviewed_at, sort_at) " +
                    "SELECT 'IMPORTED', '${hash('a')}', id, 5, 'Great', 'Ann', '2026-01-31T00:00:00Z', '2026-01-31T00:00:00Z' " +
                    "FROM products WHERE slug = 'crates'",
                "INSERT INTO reviews (origin, import_hash, product_id, rating, body, author_name, reviewed_at, sort_at) " +
                    "SELECT 'IMPORTED', '${hash('b')}', id, 5, 'Great', 'Ann', '2026-01-31T00:00:00Z', '2026-01-31T00:00:00Z' " +
                    "FROM products WHERE slug = 'keys'",
            )

            PostgresTestDatabase.startedService(config)

            assertEquals(
                listOf("d8adaa15b4cec5a236d6eb4121f896881b71d50c6f0c93db5a58662d0f9592d2", hash('b')),
                rows(connection, "SELECT import_hash FROM reviews ORDER BY id").map { it.single() },
            )
        }
    }
}
