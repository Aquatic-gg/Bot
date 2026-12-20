package gg.aquatic.bot.persistence

import gg.aquatic.bot.config.BotConfig
import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reviewfeed.FakeReviewProvider
import gg.aquatic.bot.reviewfeed.MarketplaceReview
import gg.aquatic.bot.reviewfeed.ReviewFeedPlanner
import gg.aquatic.bot.reviewfeed.store.DatabaseReviewFeedStore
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
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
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

    /** A feed row of listing '42' (product crates), last changed in 2020; a row with a message carries the hash `e...`. */
    private fun feed(
        ref: String,
        state: String,
        channel: Long? = null,
        message: Long? = null,
        misses: Int = 0,
        attempts: Int = 0,
        marketplace: String = "BUILTBYBIT",
    ) = "INSERT INTO review_feed_entries (marketplace, review_ref, listing_ref, product_id, state, channel_id, message_id, content_hash, " +
        "misses, attempts, updated_at) SELECT '$marketplace', '$ref', '42', id, '$state', ${channel ?: "NULL"}, ${message ?: "NULL"}, " +
        "${if (message == null) "NULL" else "'${hash('e')}'"}, $misses, $attempts, '$LAST_CHANGE' FROM products WHERE slug = 'crates'"

    /** A BUILTBYBIT review the old poll stored; a deleted one is a tombstone without content. */
    private fun marketReview(
        ref: String,
        state: String,
        body: String? = if (state == "DELETED") null else "text",
        delisted: Boolean = false,
        listing: String = "42",
        slug: String = "crates",
    ) = "INSERT INTO reviews (origin, marketplace, review_ref, listing_ref, product_id, rating, body, sort_at, state, delisted_at) " +
        "SELECT 'MARKETPLACE', 'BUILTBYBIT', '$ref', '$listing', id, ${if (body == null) "NULL" else "4"}, " +
        "${if (body == null) "NULL" else "'$body'"}, '2026-02-01T10:00:00Z', '$state', " +
        "${if (delisted) "'2026-02-03T10:00:00Z'" else "NULL"} FROM products WHERE slug = '$slug'"

    /**
     * Every feed state against every review state (BOT-77 hazard matrix): A an entry the planner still acts on, of a review staff
     * hid (-h) or deleted (-d); B the terminal entries of such reviews; C such reviews without any entry ('43' is not seeded);
     * D entries and a no-entry review that staff never removed; E entries without a review row; F the same ref on another
     * marketplace; G imported reviews. 24 feed rows.
     */
    private fun seedFeedMatrix(connection: Connection) = execute(
        connection,
        "INSERT INTO products (slug, name, status) VALUES ('crates', 'Crates', 'ACTIVE'), ('keys', 'Keys', 'ACTIVE')",
        "INSERT INTO review_feed_sources (marketplace, listing_ref) VALUES ('BUILTBYBIT', '42')",
        feed("a-pending-h", "PENDING"), marketReview("a-pending-h", "HIDDEN"),
        feed("a-pending-d", "PENDING"), marketReview("a-pending-d", "DELETED"),
        feed("a-posted900-h", "POSTED", 900, 9001, misses = 1), marketReview("a-posted900-h", "HIDDEN"),
        feed("a-posted900-d", "POSTED", 900, 9002, misses = 1), marketReview("a-posted900-d", "DELETED"),
        feed("a-posted901-h", "POSTED", 901, 9011), marketReview("a-posted901-h", "HIDDEN"),
        feed("a-posted901-d", "POSTED", 901, 9012), marketReview("a-posted901-d", "DELETED"),
        feed("a-removed-h", "REMOVED"), marketReview("a-removed-h", "HIDDEN"),
        feed("a-removed-d", "REMOVED"), marketReview("a-removed-d", "DELETED"),
        feed("a-failed-h", "FAILED", attempts = 5), marketReview("a-failed-h", "HIDDEN"),
        feed("a-failed-d", "FAILED", attempts = 5), marketReview("a-failed-d", "DELETED"),
        feed("b-seeded-h", "SEEDED"), marketReview("b-seeded-h", "HIDDEN"),
        feed("b-seeded-d", "SEEDED"), marketReview("b-seeded-d", "DELETED"),
        feed("b-hidden-h", "HIDDEN", 900, 9005), marketReview("b-hidden-h", "HIDDEN"),
        feed("b-hidden-d", "HIDDEN"), marketReview("b-hidden-d", "DELETED"),
        marketReview("c-none-h", "HIDDEN"),
        marketReview("c-none-d", "DELETED"),
        marketReview("c-unseeded-h", "HIDDEN", listing = "43", slug = "keys"),
        feed("d-seeded-v", "SEEDED"), marketReview("d-seeded-v", "VISIBLE"),
        feed("d-pending-v", "PENDING"), marketReview("d-pending-v", "VISIBLE"),
        feed("d-posted-v", "POSTED", 900, 9003, misses = 1), marketReview("d-posted-v", "VISIBLE"),
        feed("d-hidden-v", "HIDDEN"), marketReview("d-hidden-v", "VISIBLE"),
        feed("d-removed-v", "REMOVED"), marketReview("d-removed-v", "VISIBLE", delisted = true),
        feed("d-failed-v", "FAILED", attempts = 5), marketReview("d-failed-v", "VISIBLE", body = null),
        marketReview("d-none-v", "VISIBLE"),
        feed("e-removed", "REMOVED"),
        feed("e-posted", "POSTED", 900, 9004),
        feed("e-failed", "FAILED", attempts = 5),
        feed("a-removed-h", "REMOVED", marketplace = "SPIGOTMC"),
        "INSERT INTO reviews (origin, import_hash, rating, body, sort_at, state) VALUES " +
            "('IMPORTED', '${hash('a')}', 4, 'Imported visible', now(), 'VISIBLE'), " +
            "('IMPORTED', '${hash('b')}', 4, 'Imported hidden', now(), 'HIDDEN'), " +
            "('IMPORTED', '${hash('c')}', NULL, NULL, now(), 'DELETED')",
    )

    /** Each feed row as marketplace, ref, listing, product slug, state, channel, message, hash, misses, attempts, unchanged since 2020. */
    private fun feedRows(connection: Connection, where: String) = rows(
        connection,
        "SELECT marketplace, review_ref, listing_ref, (SELECT slug FROM products p WHERE p.id = f.product_id), state, channel_id, " +
            "message_id, content_hash, misses, attempts, (updated_at = '$LAST_CHANGE')::text FROM review_feed_entries f WHERE $where " +
            "ORDER BY marketplace, review_ref COLLATE \"C\"",
    )

    private fun afterV30WithFeedMatrix(block: (Database, Connection) -> Unit) = before(30) { config, connection ->
        seedFeedMatrix(connection)
        block(PostgresTestDatabase.startedService(config), connection)
    }

    @Test
    fun `V30 hides every feed entry the planner still acts on of a marketplace review staff hid or deleted`() {
        afterV30WithFeedMatrix { _, connection ->
            val e = hash('e')
            assertEquals(
                listOf(
                    listOf("BUILTBYBIT", "a-failed-d", "42", "crates", "HIDDEN", null, null, null, "0", "5", "false"),
                    listOf("BUILTBYBIT", "a-failed-h", "42", "crates", "HIDDEN", null, null, null, "0", "5", "false"),
                    listOf("BUILTBYBIT", "a-pending-d", "42", "crates", "HIDDEN", null, null, null, "0", "0", "false"),
                    listOf("BUILTBYBIT", "a-pending-h", "42", "crates", "HIDDEN", null, null, null, "0", "0", "false"),
                    listOf("BUILTBYBIT", "a-posted900-d", "42", "crates", "HIDDEN", "900", "9002", e, "1", "0", "false"),
                    listOf("BUILTBYBIT", "a-posted900-h", "42", "crates", "HIDDEN", "900", "9001", e, "1", "0", "false"),
                    listOf("BUILTBYBIT", "a-posted901-d", "42", "crates", "HIDDEN", "901", "9012", e, "0", "0", "false"),
                    listOf("BUILTBYBIT", "a-posted901-h", "42", "crates", "HIDDEN", "901", "9011", e, "0", "0", "false"),
                    listOf("BUILTBYBIT", "a-removed-d", "42", "crates", "HIDDEN", null, null, null, "0", "0", "false"),
                    listOf("BUILTBYBIT", "a-removed-h", "42", "crates", "HIDDEN", null, null, null, "0", "0", "false"),
                ),
                feedRows(connection, "marketplace = 'BUILTBYBIT' AND review_ref LIKE 'a-%'"),
            )
        }
    }

    @Test
    fun `V30 leaves a seeded or hidden feed entry of a marketplace review staff hid or deleted as it was`() {
        afterV30WithFeedMatrix { _, connection ->
            assertEquals(
                listOf(
                    listOf("BUILTBYBIT", "b-hidden-d", "42", "crates", "HIDDEN", null, null, null, "0", "0", "true"),
                    listOf("BUILTBYBIT", "b-hidden-h", "42", "crates", "HIDDEN", "900", "9005", hash('e'), "0", "0", "true"),
                    listOf("BUILTBYBIT", "b-seeded-d", "42", "crates", "SEEDED", null, null, null, "0", "0", "true"),
                    listOf("BUILTBYBIT", "b-seeded-h", "42", "crates", "SEEDED", null, null, null, "0", "0", "true"),
                ),
                feedRows(connection, "review_ref LIKE 'b-%'"),
            )
        }
    }

    @Test
    fun `V30 adds a hidden feed entry for a marketplace review staff hid or deleted that the feed never held`() {
        afterV30WithFeedMatrix { _, connection ->
            assertEquals(
                listOf(
                    listOf("BUILTBYBIT", "c-none-d", "42", "crates", "HIDDEN", null, null, null, "0", "0", "false"),
                    listOf("BUILTBYBIT", "c-none-h", "42", "crates", "HIDDEN", null, null, null, "0", "0", "false"),
                    listOf("BUILTBYBIT", "c-unseeded-h", "43", "keys", "HIDDEN", null, null, null, "0", "0", "false"),
                ),
                feedRows(connection, "review_ref LIKE 'c-%'"),
            )
        }
    }

    @Test
    fun `V30 adds no feed entry for a visible or imported review`() {
        afterV30WithFeedMatrix { _, connection ->
            assertEquals(24 + 3, count(connection, "SELECT count(*) FROM review_feed_entries"))
        }
    }

    @Test
    fun `V30 leaves the feed entries of reviews staff never removed as they were`() {
        afterV30WithFeedMatrix { _, connection ->
            val e = hash('e')
            assertEquals(
                listOf(
                    listOf("BUILTBYBIT", "d-failed-v", "42", "crates", "FAILED", null, null, null, "0", "5", "true"),
                    listOf("BUILTBYBIT", "d-hidden-v", "42", "crates", "HIDDEN", null, null, null, "0", "0", "true"),
                    listOf("BUILTBYBIT", "d-pending-v", "42", "crates", "PENDING", null, null, null, "0", "0", "true"),
                    listOf("BUILTBYBIT", "d-posted-v", "42", "crates", "POSTED", "900", "9003", e, "1", "0", "true"),
                    listOf("BUILTBYBIT", "d-removed-v", "42", "crates", "REMOVED", null, null, null, "0", "0", "true"),
                    listOf("BUILTBYBIT", "d-seeded-v", "42", "crates", "SEEDED", null, null, null, "0", "0", "true"),
                    listOf("BUILTBYBIT", "e-failed", "42", "crates", "FAILED", null, null, null, "0", "5", "true"),
                    listOf("BUILTBYBIT", "e-posted", "42", "crates", "POSTED", "900", "9004", e, "0", "0", "true"),
                    listOf("BUILTBYBIT", "e-removed", "42", "crates", "REMOVED", null, null, null, "0", "0", "true"),
                    listOf("SPIGOTMC", "a-removed-h", "42", "crates", "REMOVED", null, null, null, "0", "0", "true"),
                ),
                feedRows(connection, "review_ref LIKE 'd-%' OR review_ref LIKE 'e-%' OR marketplace = 'SPIGOTMC'"),
            )
        }
    }

    private fun productOf(connection: Connection, slug: String, listing: String): Product {
        val id = checkNotNull(rows(connection, "SELECT id FROM products WHERE slug = '$slug'").single().single()).toLong()
        return Product(
            id, slug, slug, null, null, null, null, ProductStatus.ACTIVE, OffsetDateTime.MIN, OffsetDateTime.MIN,
            listOf(Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/$slug.$listing/", 500, ListingCurrency.USD)),
        )
    }

    private fun listed(listing: String, vararg refs: String) =
        refs.map { MarketplaceReview(it, listing, "7", 5, "great", Instant.parse("2026-02-01T10:00:00Z")) }

    private fun planPass(database: Database, product: Product, listing: String, answer: List<MarketplaceReview>): List<String> {
        val planner = ReviewFeedPlanner(DatabaseReviewFeedStore(database), clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC))
        val writes = runBlocking { planner.plan(FakeReviewProvider(), ListingRef(product.id, listing), product, answer, emptySet(), 900L) }
        return writes.map { "${it::class.simpleName} ${it.reviewRef}" }.sorted()
    }

    @Test
    fun `after V30 a pass over a listing that lists every review writes only for reviews staff never removed`() {
        afterV30WithFeedMatrix { database, connection ->
            val answer = listed(
                "42",
                "a-pending-h", "a-pending-d", "a-posted900-h", "a-posted900-d", "a-posted901-h", "a-posted901-d",
                "a-removed-h", "a-removed-d", "a-failed-h", "a-failed-d", "b-seeded-h", "b-seeded-d", "b-hidden-h", "b-hidden-d",
                "c-none-h", "c-none-d", "d-seeded-v", "d-pending-v", "d-posted-v", "d-hidden-v", "d-removed-v", "d-failed-v",
                "d-none-v", "e-removed", "e-posted", "e-failed",
            )

            assertEquals(
                listOf(
                    "Edit d-posted-v", "Edit e-posted", "Post d-failed-v", "Post d-none-v", "Post d-pending-v", "Post d-removed-v",
                    "Post e-failed", "Post e-removed",
                ),
                planPass(database, productOf(connection, "crates", "42"), "42", answer),
            )
        }
    }

    @Test
    fun `after V30 a listing seeded later never posts a review V30 hid`() {
        afterV30WithFeedMatrix { database, connection ->
            val keys = productOf(connection, "keys", "43")
            planPass(database, keys, "43", listed("43", "c-unseeded-h"))

            assertEquals(
                emptyList<String>() to listOf(listOf("HIDDEN")),
                planPass(database, keys, "43", listed("43", "c-unseeded-h")) to
                    rows(connection, "SELECT state FROM review_feed_entries WHERE review_ref = 'c-unseeded-h'"),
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

    private companion object {
        const val LAST_CHANGE = "2020-01-01 00:00:00+00"
    }
}
