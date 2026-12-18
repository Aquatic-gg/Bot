package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductTable
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class MarketplaceVersionStoreIT {
    private val fixture = ExpiryFixture()
    private val store = MarketplaceVersionStore(fixture.database)
    private val product = fixture.product()
    private val t0 = Instant.parse("2026-06-01T00:00:00Z")
    private val released = Instant.parse("2026-05-01T00:00:00Z")

    private fun record(read: VersionRead, at: Instant, resource: String = "42", market: Marketplace = Marketplace.BUILTBYBIT) =
        runBlocking { store.record(product, market, resource, read, at) }

    private fun row(market: Marketplace = Marketplace.BUILTBYBIT) = runBlocking { store.all() }.single { it.marketplace == market }

    @Test
    fun `a success stores the value and a failure after it keeps the value and moves the attempt`() {
        assertTrue(record(VersionRead.Found("1.0", released), t0))
        val later = t0.plus(Duration.ofHours(1))
        assertTrue(record(VersionRead.Failed("http"), later))

        val stored = row()
        assertEquals("1.0", stored.version)
        assertEquals(released, stored.releasedAt)
        assertEquals(t0, stored.checkedAt)
        assertEquals(later, stored.attemptedAt)
        assertEquals("http", stored.failure)
    }

    @Test
    fun `a failure before any success stores no value and a later success clears the failure`() {
        record(VersionRead.Failed("missing"), t0)
        assertNull(row().version)
        assertNull(row().checkedAt)

        record(VersionRead.Found("2.0", null), t0.plusSeconds(60))

        assertEquals("2.0", row().version)
        assertNull(row().failure)
    }

    @Test
    fun `another resource id resets the row so the old value is never carried over`() {
        record(VersionRead.Found("1.0", released), t0)

        record(VersionRead.Failed("http"), t0.plusSeconds(60), resource = "43")

        val stored = row()
        assertEquals("43", stored.resourceId)
        assertNull(stored.version)
        assertNull(stored.checkedAt)
    }

    @Test
    fun `a write older than the stored attempt is ignored`() {
        record(VersionRead.Found("2.0", null), t0.plusSeconds(100))

        assertFalse(record(VersionRead.Found("1.0", null), t0))

        assertEquals("2.0", row().version)
    }

    @Test
    fun `a rate limit writes nothing`() {
        assertFalse(record(VersionRead.RateLimited(Duration.ofMinutes(1)), t0))

        assertTrue(runBlocking { store.all() }.isEmpty())
    }

    @Test
    fun `prune removes the rows of listings that are gone`() {
        record(VersionRead.Found("1.0", null), t0)
        record(VersionRead.Found("1.1", null), t0, resource = "38", market = Marketplace.POLYMART)

        val removed = runBlocking { store.prune(setOf(product to Marketplace.POLYMART)) }

        assertEquals(1, removed)
        assertEquals(listOf(Marketplace.POLYMART), runBlocking { store.all() }.map { it.marketplace })
    }

    @Test
    fun `deleting the product deletes its rows`() {
        record(VersionRead.Found("1.0", null), t0)

        runBlocking {
            fixture.database.transaction { ProductTable.deleteWhere { ProductTable.id eq product } }
        }
        assertTrue(runBlocking { store.all() }.isEmpty())
    }
}
