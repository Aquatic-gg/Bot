package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.assets.AssetFixture
import gg.aquatic.bot.assets.grant.AssetGrant
import gg.aquatic.bot.assets.grant.GrantSource
import gg.aquatic.bot.product.Marketplace
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

@Tag("integration")
class ReviewCheckStoreIT {
    private val fixture = AssetFixture()
    private val checks = ReviewCheckStore(fixture.database)
    private val member = 424242L
    private val t0 = Instant.parse("2026-03-01T10:00:00Z")

    private fun grant(id: Long, productId: Long, marketplace: Marketplace?) = AssetGrant(
        id, member, productId, null, if (marketplace == null) GrantSource.STAFF else GrantSource.MARKETPLACE_REVIEW, marketplace, t0, null, null,
    )

    @Test
    fun `recording the same key twice keeps one row with the second outcome, listed first`() = runBlocking {
        val crates = fixture.product("crates")
        val tags = fixture.product("tags")

        checks.record(member, crates, Marketplace.BUILTBYBIT, ReviewCheckOutcome.NOT_REVIEWED, t0)
        checks.record(member, tags, Marketplace.BUILTBYBIT, ReviewCheckOutcome.GRANTED, t0.plusSeconds(5))
        checks.record(member, crates, Marketplace.BUILTBYBIT, ReviewCheckOutcome.GRANTED, t0.plusSeconds(10))

        val rows = checks.search(ReviewCheckFilter()).map { it.second }
        assertEquals(listOf(crates, tags), rows.map { it.productId })
        assertEquals(ReviewCheckOutcome.GRANTED, rows.first().outcome)
        assertEquals(t0.plusSeconds(10), rows.first().checkedAt)
        assertEquals(listOf(tags), checks.search(ReviewCheckFilter(before = checks.search(ReviewCheckFilter()).first().first)).map { it.second.productId })
        assertEquals(listOf(crates), checks.search(ReviewCheckFilter(productId = crates)).map { it.second.productId })
    }

    @Test
    fun `an older check does not overwrite a newer one`() = runBlocking {
        val crates = fixture.product()

        checks.record(member, crates, Marketplace.POLYMART, ReviewCheckOutcome.GRANTED, t0.plusSeconds(60))
        checks.record(member, crates, Marketplace.POLYMART, ReviewCheckOutcome.LOOKUP_UNAVAILABLE, t0)

        val row = checks.search(ReviewCheckFilter(memberDiscordId = member)).single().second
        assertEquals(ReviewCheckOutcome.GRANTED, row.outcome)
        assertEquals(t0.plusSeconds(60), row.checkedAt)
    }

    @Test
    fun `a grant shows the check of its marketplace and a staff grant the newest check of the product`() = runBlocking {
        val crates = fixture.product()
        checks.record(member, crates, Marketplace.BUILTBYBIT, ReviewCheckOutcome.NOT_REVIEWED, t0)
        checks.record(member, crates, Marketplace.POLYMART, ReviewCheckOutcome.LOOKUP_UNAVAILABLE, t0.plusSeconds(30))

        val latest = checks.latestFor(
            listOf(grant(1, crates, Marketplace.BUILTBYBIT), grant(2, crates, null), grant(3, crates, Marketplace.SPIGOTMC), grant(4, crates + 1, null)),
        )

        assertEquals(ReviewCheckOutcome.NOT_REVIEWED, latest[1]?.outcome)
        assertEquals(Marketplace.POLYMART, latest[2]?.marketplace)
        assertEquals(setOf(1L, 2L), latest.keys)
        assertEquals(emptyMap(), checks.latestFor(emptyList()))
    }

    @Test
    fun `a check row holds only the planned columns`() = runBlocking {
        checks.record(member, fixture.product(), Marketplace.BUILTBYBIT, ReviewCheckOutcome.GRANTED, t0)

        val columns = fixture.database.transaction {
            exec("SELECT column_name FROM information_schema.columns WHERE table_name = 'asset_review_checks' ORDER BY column_name") {
                buildList { while (it.next()) add(it.getString(1)) }
            }.orEmpty()
        }

        assertEquals(listOf("checked_at", "id", "marketplace", "member_discord_id", "outcome", "product_id"), columns)
    }
}
