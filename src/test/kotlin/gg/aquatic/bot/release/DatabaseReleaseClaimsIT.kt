package gg.aquatic.bot.release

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("integration")
class DatabaseReleaseClaimsIT {
    private val database = PostgresTestDatabase.startedService()
    private val claims = DatabaseReleaseClaims(database)
    private val at = Instant.parse("2026-03-01T12:00:00Z")

    private fun product(slug: String): Long = runBlocking {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, null, null)).value
        val result = ProductService(AuditedTransactions(database)).create(Actor.Staff(111L), checkNotNull(Reason.parse("because tests")), input)
        assertIs<ProductResult.Ok<Product>>(result).value.id
    }

    private fun claim(productId: Long, tag: String = "v1.0.0", delivery: String = "d1") =
        ReleaseClaim(productId, tag, delivery, "Crates v1.0.0", "Changes", "https://github.com/a/b/releases/tag/v1.0.0", at, at)

    @Test
    fun `the same tag claimed with two delivery ids is won once`() = runBlocking {
        val id = product("crates-once")

        assertTrue(claims.claim(claim(id, delivery = "first")))
        assertEquals(false, claims.claim(claim(id, delivery = "second")))

        assertEquals("first", claims.find(id, "v1.0.0")?.deliveryId)
    }

    @Test
    fun `a tag with and without its v is one release, whichever arrived first`() = runBlocking {
        val withV = product("crates-v")
        val bare = product("crates-bare")

        assertTrue(claims.claim(claim(withV, tag = "v1.0.0")))
        assertEquals(false, claims.claim(claim(withV, tag = "1.0.0")))
        assertEquals(false, claims.claim(claim(withV, tag = "V1.0.0")))
        assertEquals("v1.0.0", claims.find(withV, "1.0.0")?.tag)

        assertTrue(claims.claim(claim(bare, tag = "1.0.0")))
        assertEquals(false, claims.claim(claim(bare, tag = "v1.0.0")))
        assertEquals("1.0.0", claims.find(bare, "v1.0.0")?.tag)
        assertEquals(1, claims.pending(at.plusSeconds(3600), 5).count { it.productId == bare })
    }

    @Test
    fun `both spellings of a tag arriving together are won once`() = runBlocking {
        val id = product("crates-spelling-race")

        val results = (1..12).map { n -> async(Dispatchers.IO) { claims.claim(claim(id, tag = if (n % 2 == 0) "v1.0.0" else "1.0.0", delivery = "d$n")) } }.awaitAll()

        assertEquals(1, results.count { it })
    }

    @Test
    fun `concurrent claims of one release are won by exactly one`() = runBlocking {
        val id = product("crates-race")

        val results = (1..12).map { n -> async(Dispatchers.IO) { claims.claim(claim(id, delivery = "d$n")) } }.awaitAll()

        assertEquals(1, results.count { it })
    }

    @Test
    fun `another tag or another product is a different release`() = runBlocking {
        val one = product("crates-a")
        val two = product("crates-b")

        assertTrue(claims.claim(claim(one)))
        assertTrue(claims.claim(claim(one, tag = "v1.0.1")))
        assertTrue(claims.claim(claim(two)))
    }

    @Test
    fun `a posted claim is no longer pending and cannot be posted twice`() = runBlocking {
        val id = product("crates-posted")
        claims.claim(claim(id))

        assertTrue(claims.markPosted(id, "v1.0.0", 55L, at.plusSeconds(5)))
        assertEquals(false, claims.markPosted(id, "v1.0.0", 56L, at.plusSeconds(6)))

        assertEquals(ReleaseClaimStatus.POSTED, claims.find(id, "v1.0.0")?.status)
        assertEquals(emptyList(), claims.pending(at.plusSeconds(3600), 5))
    }

    @Test
    fun `a pending row beside the posted other spelling of its tag finds the posted one and leaves the retry once dropped`() = runBlocking {
        val id = product("crates-twin")
        claims.claim(claim(id, tag = "1.0.0"))
        claims.markPosted(id, "1.0.0", 55L, at.plusSeconds(5))
        // A row from before both spellings became one release; claim() refuses it today.
        database.transaction {
            exec(
                "INSERT INTO release_claims (product_id, tag, title, body, published_at, status, attempts, claimed_at) " +
                    "VALUES ($id, 'v1.0.0', 'Crates v1.0.0', 'Changes', now(), 'PENDING', 0, TIMESTAMPTZ '2026-03-01T11:00:00Z')",
            )
        }

        assertEquals(listOf("v1.0.0"), claims.pending(at.plusSeconds(3600), 5).filter { it.productId == id }.map { it.tag })
        assertEquals("1.0.0", claims.find(id, "v1.0.0")?.tag)
        assertEquals(ReleaseClaimStatus.POSTED, claims.find(id, "v1.0.0")?.status)

        claims.markDropped(id, "v1.0.0")

        assertEquals(emptyList(), claims.pending(at.plusSeconds(3600), 5).filter { it.productId == id })
        assertEquals(ReleaseClaimStatus.POSTED, claims.find(id, "1.0.0")?.status)
    }

    @Test
    fun `pending lists claims that are old enough and not out of attempts`() = runBlocking {
        val id = product("crates-pending")
        claims.claim(claim(id, "v1"))
        claims.claim(claim(id, "v2").copy(claimedAt = at.plusSeconds(600)))
        claims.claim(claim(id, "v3"))
        repeat(5) { claims.markFailed(id, "v3") }

        val listed = claims.pending(at.plusSeconds(60), 5)

        assertEquals(listOf("v1"), listed.map { it.tag })
        assertEquals(0, listed.single().attempts)
        assertNull(claims.find(id, "missing"))
    }
}
