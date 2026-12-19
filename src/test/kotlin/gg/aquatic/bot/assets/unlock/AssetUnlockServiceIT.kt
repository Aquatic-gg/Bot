package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetFixture
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.marketplace.ListingRefs
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.store.MarketplacePurchaseTable
import gg.aquatic.bot.marketplace.store.PurchaseLinkStatus
import gg.aquatic.bot.product.Listing
import gg.aquatic.bot.product.ListingCurrency
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Tag
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@Tag("integration")
class AssetUnlockServiceIT {
    private val fixture = AssetFixture()
    private val member = 424242L
    private val now = OffsetDateTime.now()

    private class FakeLookup(var answer: ProviderResult<Boolean>) : ReviewLookup {
        val calls = mutableListOf<Pair<Long, Set<String>>>()

        override suspend fun hasReview(resourceId: Long, buyerRefs: Set<String>): ProviderResult<Boolean> {
            calls += resourceId to buyerRefs
            return answer
        }
    }

    private class Setup(val service: AssetUnlockService, val lookup: FakeLookup, val product: Long, val asset: Long)

    private fun setup(
        answer: ProviderResult<Boolean> = ProviderResult.Ok(true),
        marketplace: Marketplace = Marketplace.BUILTBYBIT,
        listed: Boolean = true,
        state: PurchaseLinkStatus? = PurchaseLinkStatus.ACTIVE,
        slug: String = "crates",
        checks: ReviewCheckStore = fixture.checks,
        clock: Clock = Clock.systemUTC(),
    ): Setup = runBlocking {
        val product = fixture.product(slug)
        val asset = fixture.asset(product, AssetAccess.REVIEW_LOCKED, marketplace)
        val licenseId = fixture.licenses.let { fixture.audited.write(fixture.staff, fixture.reason) { scope -> it.create(scope, product, member, LicenseSource.MANUAL) } }.id
        if (state != null) {
            fixture.database.transaction {
                MarketplacePurchaseTable.insert {
                    it[MarketplacePurchaseTable.marketplace] = Marketplace.BUILTBYBIT.name
                    it[paymentRef] = "pay-$licenseId"
                    it[buyerRef] = "7"
                    it[MarketplacePurchaseTable.productId] = product
                    it[MarketplacePurchaseTable.licenseId] = licenseId
                    it[MarketplacePurchaseTable.state] = state.name
                }
            }
        }
        val listings = if (listed) listOf(Listing(Marketplace.BUILTBYBIT, "https://builtbybit.com/resources/crates.5/", 1000, ListingCurrency.USD)) else emptyList()
        val refs = ListingRefs { listOf(Product(product, slug, "Crates", null, null, null, null, ProductStatus.ACTIVE, now, now, listings)) }
        val lookup = FakeLookup(answer)
        Setup(AssetUnlockService(fixture.database, fixture.store, fixture.grants, checks, lookup, refs, clock), lookup, product, asset.id)
    }

    private fun count(sql: String): Long = runBlocking {
        fixture.database.transaction {
            exec(sql) {
                it.next()
                it.getLong(1)
            } ?: 0L
        }
    }

    @Test
    fun `a confirmed review grants the product and writes one unlock entry`() = runBlocking {
        val s = setup()

        assertEquals(UnlockResult.Unlocked, s.service.check(member, s.asset))

        assertEquals(listOf(5L to setOf("7")), s.lookup.calls)
        assertEquals(1L, count("SELECT count(*) FROM asset_unlock_grants"))
        assertEquals(1L, count("SELECT count(*) FROM audit_log WHERE action = 'asset.unlock'"))
    }

    @Test
    fun `other reviewers only is not found and grants nothing`() = runBlocking {
        val s = setup(ProviderResult.Ok(false))

        assertEquals(UnlockResult.NotFound, s.service.check(member, s.asset))
        assertEquals(0L, count("SELECT count(*) FROM asset_unlock_grants"))
    }

    @Test
    fun `a failed or rate limited lookup is unavailable and grants nothing`() = runBlocking {
        for ((index, answer) in listOf(ProviderResult.Failed("boom"), ProviderResult.RateLimited(Duration.ofSeconds(5))).withIndex()) {
            val s = setup(answer, slug = "crates$index")

            assertEquals(UnlockResult.Unavailable, s.service.check(member, s.asset))
            assertEquals(0L, count("SELECT count(*) FROM asset_unlock_grants"))
        }
    }

    @Test
    fun `a locked asset of another marketplace asks the marketplace nothing`() = runBlocking {
        val s = setup(marketplace = Marketplace.POLYMART)

        assertEquals(UnlockResult.ManualOnly(Marketplace.POLYMART), s.service.check(member, s.asset))
        assertEquals(emptyList(), s.lookup.calls)
    }

    @Test
    fun `a refunded purchase only is not linked and asks nothing`() = runBlocking {
        val s = setup(state = PurchaseLinkStatus.REFUNDED)

        assertEquals(UnlockResult.NotLinked, s.service.check(member, s.asset))
        assertEquals(emptyList(), s.lookup.calls)
    }

    @Test
    fun `no purchase at all is not linked`() = runBlocking {
        val s = setup(state = null)

        assertEquals(UnlockResult.NotLinked, s.service.check(member, s.asset))
        assertEquals(emptyList(), s.lookup.calls)
    }

    @Test
    fun `a product with no readable BuiltByBit listing cannot be checked`() = runBlocking {
        val s = setup(listed = false)

        assertEquals(UnlockResult.ManualOnly(Marketplace.BUILTBYBIT), s.service.check(member, s.asset))
        assertEquals(emptyList(), s.lookup.calls)
    }

    @Test
    fun `a second check within five minutes is a cooldown and asks nothing`() = runBlocking {
        val s = setup(ProviderResult.Ok(false))

        assertEquals(UnlockResult.NotFound, s.service.check(member, s.asset))
        val second = assertIs<UnlockResult.Cooldown>(s.service.check(member, s.asset))

        assertEquals(true, second.seconds in 1..300)
        assertEquals(1, s.lookup.calls.size)
    }

    @Test
    fun `a member without access to the asset is refused without a lookup`() = runBlocking {
        val s = setup()

        assertEquals(UnlockResult.NoAccess, s.service.check(member + 1, s.asset))
        assertEquals(UnlockResult.NoAccess, s.service.check(member, s.asset + 1000))
        assertEquals(emptyList(), s.lookup.calls)
    }

    @Test
    fun `an unlocked asset reports already open`() = runBlocking {
        val s = setup()
        s.service.check(member, s.asset)

        assertEquals(UnlockResult.AlreadyOpen, s.service.check(member, s.asset))
    }

    private fun stored(): List<Pair<ReviewCheckOutcome, Instant>> = runBlocking {
        fixture.checks.search(ReviewCheckFilter(memberDiscordId = member, productId = null, before = null, limit = 10))
            .map { it.second.outcome to it.second.checkedAt }
    }

    @Test
    fun `each lookup outcome is stored with the clock time`() = runBlocking {
        val at = Instant.parse("2026-03-04T05:06:07Z")
        val clock = Clock.fixed(at, ZoneOffset.UTC)
        val cases = listOf(
            ProviderResult.Ok(true) to ReviewCheckOutcome.GRANTED,
            ProviderResult.Ok(false) to ReviewCheckOutcome.NOT_REVIEWED,
            ProviderResult.Failed("boom") to ReviewCheckOutcome.LOOKUP_UNAVAILABLE,
            ProviderResult.RateLimited(Duration.ofSeconds(5)) to ReviewCheckOutcome.LOOKUP_UNAVAILABLE,
        )
        for ((index, case) in cases.withIndex()) {
            val s = setup(case.first, slug = "crates$index", clock = clock)
            s.service.check(member, s.asset)

            val row = fixture.checks.search(ReviewCheckFilter(memberDiscordId = member, productId = s.product, before = null, limit = 10)).single().second
            assertEquals(case.second, row.outcome)
            assertEquals(at, row.checkedAt)
            assertEquals(Marketplace.BUILTBYBIT, row.marketplace)
        }
    }

    @Test
    fun `a check that asked nothing stores nothing`() = runBlocking {
        setup(marketplace = Marketplace.POLYMART).let { it.service.check(member, it.asset) }
        setup(state = PurchaseLinkStatus.REFUNDED, slug = "crates-b").let { it.service.check(member, it.asset) }
        setup(state = null, slug = "crates-c").let { it.service.check(member, it.asset) }
        setup(listed = false, slug = "crates-d").let { it.service.check(member, it.asset) }
        setup(slug = "crates-e").let { it.service.check(member + 1, it.asset) }
        val notReviewed = setup(ProviderResult.Ok(false), slug = "crates-f").let {
            it.service.check(member, it.asset)
            assertIs<UnlockResult.Cooldown>(it.service.check(member, it.asset))
            it.product
        }
        val granted = setup(slug = "crates-g").let {
            it.service.check(member, it.asset)
            assertEquals(UnlockResult.AlreadyOpen, it.service.check(member, it.asset))
            it.product
        }

        val rows = fixture.checks.search(ReviewCheckFilter(memberDiscordId = member, productId = null, before = null, limit = 10))
            .associate { it.second.productId to it.second.outcome }
        assertEquals(mapOf(notReviewed to ReviewCheckOutcome.NOT_REVIEWED, granted to ReviewCheckOutcome.GRANTED), rows)
    }

    @Test
    fun `a storage error while recording does not change the answer`() = runBlocking {
        val broken = mockk<ReviewCheckStore>()
        coEvery { broken.record(any(), any(), any(), any(), any()) } throws IllegalStateException("db down")

        val unlocked = setup(checks = broken)
        assertEquals(UnlockResult.Unlocked, unlocked.service.check(member, unlocked.asset))
        val notFound = setup(ProviderResult.Ok(false), slug = "crates-b", checks = broken)
        assertEquals(UnlockResult.NotFound, notFound.service.check(member, notFound.asset))
    }
}
