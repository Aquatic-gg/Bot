package gg.aquatic.bot.product

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.config.BotConfig
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.persistence.PostgresTestDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class SlugLockIT {
    private val config: BotConfig = PostgresTestDatabase.freshConfig()
    private val database = Database(config).also { runBlocking { it.start() } }
    private val service = ProductService(AuditedTransactions(database))
    private val catalog = ProductCatalog(database)
    private val staff = Actor.Staff(111L)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun connect(): Connection = DriverManager.getConnection(config.databaseUrl, config.databaseUser, config.databasePassword)

    private fun createProduct(slug: String): Long {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, "https://example.com/v", "1.21")).value
        return runBlocking { assertIs<ProductResult.Ok<Product>>(service.create(staff, reason, input)).value.id }
    }

    private fun rename(slug: String, newSlug: String): ProductResult<Product> {
        val patch = assertIs<Validation.Valid<ProductPatch>>(ProductRules.patch(newSlug = newSlug)).value
        return runBlocking { service.update(staff, reason, slug, patch) }
    }

    private fun insertLicense(connection: Connection, productId: Long) {
        connection.prepareStatement("INSERT INTO licenses (product_id, holder_discord_id, source, status) VALUES (?, 1, 'MANUAL', 'ACTIVE')").use {
            it.setLong(1, productId)
            it.executeUpdate()
        }
    }

    @Test
    fun `the database refuses a slug change once a license exists even without the service`() {
        val locked = createProduct("crates")
        val free = createProduct("tags")
        connect().use { connection ->
            insertLicense(connection, locked)

            val failure = assertFailsWith<SQLException> {
                connection.createStatement().use { it.executeUpdate("UPDATE products SET slug = 'renamed' WHERE id = $locked") }
            }
            assertTrue("slug_locked" in failure.message.orEmpty(), failure.message)
            assertEquals(1, connection.createStatement().use { it.executeUpdate("UPDATE products SET slug = 'renamed' WHERE id = $free") })
            assertEquals(1, connection.createStatement().use { it.executeUpdate("UPDATE products SET name = 'Other' WHERE id = $locked") })
        }
    }

    @Test
    fun `a rename that waits for a license insert in flight is refused after that commit`() = runBlocking {
        val productId = createProduct("crates")
        connect().use { writer ->
            writer.autoCommit = false
            insertLicense(writer, productId)

            val renamed = async(Dispatchers.IO) { rename("crates", "crates-pro") }
            connect().use { observer -> awaitLockWait(observer) }
            writer.commit()

            assertEquals(ProductResult.Rejected(ProductError.SlugLocked("crates")), renamed.await())
        }
        assertEquals("crates", catalog.admin("crates")?.slug)
    }

    /** Polls until the rename's `FOR UPDATE` is parked on the license insert's key-share lock, so the order is not left to timing. */
    private fun awaitLockWait(observer: Connection) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!lockWaiting(observer)) {
            check(System.nanoTime() < deadline) { "the rename never waited for the license insert's lock" }
            Thread.onSpinWait()
        }
    }

    private fun lockWaiting(observer: Connection): Boolean =
        observer.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT 1 FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock' AND query ILIKE '%FOR UPDATE%'",
            ).use { it.next() }
        }
}
