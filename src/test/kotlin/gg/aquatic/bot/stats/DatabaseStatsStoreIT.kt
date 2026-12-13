package gg.aquatic.bot.stats

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.stats.source.SourceRef
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@Tag("integration")
class DatabaseStatsStoreIT {
    private val database = PostgresTestDatabase.startedService()
    private val store = DatabaseStatsStore(database)
    private val at = Instant.parse("2026-03-01T12:00:00Z")
    private val later = Instant.parse("2026-03-01T13:00:00Z")

    private fun product(slug: String): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, null, null)).value
        val result = ProductService(AuditedTransactions(database)).create(Actor.Staff(111L), checkNotNull(Reason.parse("because tests")), input)
        assertIs<ProductResult.Ok<Product>>(result).value.id
    }

    private val market = MarketStats("spiget:1", "1.4.0", listOf("1.20", "1.21"), 4.63, 128, null, at)
    private val servers = ServerStats(777, 120, 3400, at)

    @Test
    fun `each group is written and read back as it was saved`() {
        val id = product("crates")
        runBlocking {
            store.saveMarket(id, market)
            store.saveServers(id, servers)
            store.saveRelease(id, ReleaseStats("v1.5.0", later))
        }

        assertEquals(ProductStats(id, market, servers, ReleaseStats("v1.5.0", later)), runBlocking { store.find(id) })
        assertEquals(mapOf(id to runBlocking { store.find(id) }), runBlocking { store.all() })
    }

    @Test
    fun `saving one group never touches the columns of another`() {
        val id = product("crates")
        runBlocking {
            store.saveMarket(id, market)
            store.saveServers(id, servers)
            store.saveRelease(id, ReleaseStats("v1.5.0", later))
        }

        runBlocking { store.saveMarket(id, market.copy(version = "1.5.0", versionChangedAt = later, fetchedAt = later)) }
        runBlocking { store.saveServers(id, servers.copy(servers = 130, fetchedAt = later)) }

        val read = checkNotNull(runBlocking { store.find(id) })
        assertEquals("1.5.0", read.market.version)
        assertEquals(130, read.servers.servers)
        assertEquals(ReleaseStats("v1.5.0", later), read.release)
        runBlocking { store.saveRelease(id, ReleaseStats("v1.6.0", later)) }
        val afterRelease = checkNotNull(runBlocking { store.find(id) })
        assertEquals(read.market, afterRelease.market)
        assertEquals(read.servers, afterRelease.servers)
    }

    @Test
    fun `a failure keeps the stored numbers and records only the failure`() {
        val id = product("crates")
        runBlocking { store.saveMarket(id, market) }

        runBlocking { store.saveMarket(id, market.failed(SourceRef.Spiget(1), "http 503", later)) }

        assertEquals(market.copy(failedAt = later, error = "http 503"), checkNotNull(runBlocking { store.find(id) }).market)
    }

    @Test
    fun `a product with no stored numbers reads as none`() {
        val id = product("crates")

        assertNull(runBlocking { store.find(id) })
        assertEquals(emptyMap(), runBlocking { store.all() })
    }
}
