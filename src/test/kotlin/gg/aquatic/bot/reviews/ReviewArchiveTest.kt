package gg.aquatic.bot.reviews

import gg.aquatic.bot.marketplace.ListingRef
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reviewfeed.BuyerBadgeSource
import gg.aquatic.bot.reviewfeed.FakeReviewProvider
import gg.aquatic.bot.reviewfeed.MarketplaceReview
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReviewArchiveTest {
    private val store = InMemoryReviewStore()
    private val provider = FakeReviewProvider()
    private val buyers = mutableSetOf<String>()
    private val archive = ReviewArchive(store, BuyerBadgeSource { _, _, reviewers, _ -> reviewers.filter { it in buyers }.toSet() })
    private val listing = ListingRef(1L, "100")
    private val product = Product(
        1L, "crates", "Crates", null, null, null, null, ProductStatus.ACTIVE, OffsetDateTime.MIN, OffsetDateTime.MIN,
        listOf(Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/crates.100/", 500, ListingCurrency.USD)),
    )

    private fun review(ref: String, text: String = "great", reviewer: String = "7") =
        MarketplaceReview(ref, "100", reviewer, 4, text, Instant.ofEpochSecond(1_700_000_000L + ref.toLong()))

    private suspend fun archive(vararg reviews: MarketplaceReview, lookups: ReviewArchive.Lookups = archive.lookups()) =
        archive.archive(provider, listing, product, reviews.toList(), lookups)

    @Test
    fun `a stored review carries the cleaned text, the badge and the listing link, never the buyer id`() = runTest {
        buyers += "7"

        val archived = archive(review("1", text = "a\r\nb\u0007c"), review("2", reviewer = "8"))

        val first = store.recorded.getValue(Marketplace.BUILTBYBIT to "1")
        assertEquals(ReviewRecord("1", 4, "a\nbc", Instant.ofEpochSecond(1_700_000_001L), true, "https://builtbybit.com/resources/crates.100/"), first)
        assertEquals(false, store.recorded.getValue(Marketplace.BUILTBYBIT to "2").verifiedBuyer)
        assertEquals(setOf("7"), archived.badged)
        assertEquals(emptySet(), archived.suppressed)
    }

    @Test
    fun `the refs staff hid or deleted come back as suppressed`() = runTest {
        store.suppressedRefs += setOf("1", "9")

        assertEquals(setOf("1", "9"), archive(review("1")).suppressed)
    }

    @Test
    fun `an author name is stored from the provider and asked for once`() = runTest {
        provider.names = { ProviderResult.Ok("Steve ${it.reviewRef}") }

        archive(review("1"), review("2"))
        archive(review("1"), review("2"))

        assertEquals(mapOf(Marketplace.BUILTBYBIT to "1" to "Steve 1", Marketplace.BUILTBYBIT to "2" to "Steve 2"), store.authors)
        assertEquals(listOf("1", "2"), provider.nameLookups)
    }

    @Test
    fun `at most ten names are looked up per pass, the rest wait for the next one`() = runTest {
        provider.names = { ProviderResult.Ok("name ${it.reviewRef}") }
        val reviews = (1..25).map { review(it.toString()) }.toTypedArray()

        archive(*reviews, lookups = archive.lookups())
        assertEquals(10, store.authors.size)
        archive(*reviews, lookups = archive.lookups())
        assertEquals(20, store.authors.size)
        assertEquals(20, provider.nameLookups.size)
    }

    @Test
    fun `one lookup budget spans the listings of a pass`() = runTest {
        provider.names = { ProviderResult.Ok("n${it.reviewRef}") }
        val lookups = archive.lookups()
        val first = (1..8).map { review(it.toString()) }.toTypedArray()
        val second = (11..18).map { review(it.toString()) }.toTypedArray()

        archive(*first, lookups = lookups)
        archive(*second, lookups = lookups)

        assertEquals(10, provider.nameLookups.size)
    }

    @Test
    fun `a rate limit ends the lookups of the pass and a failure is retried on the next pass`() = runTest {
        provider.names = { ProviderResult.RateLimited(Duration.ofSeconds(30)) }
        val lookups = archive.lookups()

        archive(review("1"), review("2"), lookups = lookups)
        archive(review("1"), review("2"), lookups = lookups)
        assertEquals(1, provider.nameLookups.size)

        provider.names = { ProviderResult.Failed("http 500") }
        archive(review("1"), review("2"))
        provider.names = { ProviderResult.Ok("Alex") }
        archive(review("1"), review("2"))

        assertEquals(setOf("Alex"), store.authors.values.toSet())
        assertEquals(2, store.authors.size)
    }

    @Test
    fun `a review the marketplace cannot name is not asked about again`() = runTest {
        provider.names = { ProviderResult.Ok(null) }

        repeat(3) { archive(review("1")) }

        assertEquals(1, provider.nameLookups.size)
        assertNull(store.authors[Marketplace.BUILTBYBIT to "1"])
    }

    @Test
    fun `a returned name that is not a valid author is not stored`() = runTest {
        provider.names = { ProviderResult.Ok("x".repeat(65)) }

        archive(review("1"))

        assertEquals(emptyMap(), store.authors)
    }
}
