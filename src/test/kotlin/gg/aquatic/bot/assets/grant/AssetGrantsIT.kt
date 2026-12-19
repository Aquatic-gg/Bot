package gg.aquatic.bot.assets.grant

import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetFixture
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.product.Marketplace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class AssetGrantsIT {
    private val fixture = AssetFixture()
    private val grants = fixture.grants
    private val member = 424242L

    private fun count(sql: String): Long = runBlocking {
        fixture.database.transaction {
            exec(sql) {
                it.next()
                it.getLong(1)
            } ?: 0L
        }
    }

    @Test
    fun `two concurrent review grants leave one live row and one entry`() = runBlocking {
        val crates = fixture.product()

        val results = (1..2).map { async(Dispatchers.IO) { grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT) } }.awaitAll()

        assertEquals(1, results.count { it is GrantResult.Granted })
        assertEquals(1, results.count { it == GrantResult.AlreadyGranted })
        assertEquals(1L, count("SELECT count(*) FROM asset_unlock_grants WHERE revoked_at IS NULL"))
        assertEquals(1L, count("SELECT count(*) FROM audit_log WHERE action = 'asset.unlock'"))
    }

    @Test
    fun `revoking ends the grant, a second revoke changes nothing and the member can be unlocked again`() = runBlocking {
        val crates = fixture.product()
        val asset = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val granted = assertIs<GrantResult.Granted>(grants.grantStaff(fixture.staff, fixture.reason, member, crates, asset.id)).grant
        assertTrue(grants.has(member, crates, asset.id, Marketplace.BUILTBYBIT))
        assertEquals(GrantResult.AlreadyGranted, grants.grantStaff(fixture.staff, fixture.reason, member, crates, asset.id))

        val revoked = assertIs<RevokeResult.Revoked>(grants.revoke(fixture.staff, fixture.reason, granted.id))
        val again = grants.revoke(fixture.staff, fixture.reason, granted.id)

        assertTrue(revoked.grant.revoked)
        assertEquals(RevokeResult.AlreadyRevoked, again)
        assertEquals(RevokeResult.Missing, grants.revoke(fixture.staff, fixture.reason, 9999L))
        assertFalse(grants.has(member, crates, asset.id, Marketplace.BUILTBYBIT))
        assertEquals(listOf("asset.create", "asset.upload", "asset.grant", "asset.revoke_grant"), fixture.history(asset.id).map { it.action.value })
        assertIs<GrantResult.Granted>(grants.grantStaff(fixture.staff, fixture.reason, member, crates, asset.id))
        val live = grants.search(GrantFilter(memberDiscordId = member))
        assertEquals(1, live.size)
        assertTrue(live.single().id != granted.id)
        assertEquals(2, grants.search(GrantFilter(memberDiscordId = member, includeRevoked = true)).size)
    }

    @Test
    fun `a product grant covers every locked asset of the product, an asset grant only its asset, and never another product`() = runBlocking {
        val crates = fixture.product("crates")
        val tags = fixture.product("tags")
        val first = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val second = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val foreign = fixture.asset(tags, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)

        assertEquals(GrantResult.AssetMismatch, grants.grantStaff(fixture.staff, fixture.reason, member, crates, foreign.id))
        assertEquals(GrantResult.ProductMissing, grants.grantStaff(fixture.staff, fixture.reason, member, 9999L, null))
        grants.grantStaff(fixture.staff, fixture.reason, member, crates, first.id)

        assertTrue(grants.has(member, crates, first.id, Marketplace.BUILTBYBIT))
        assertFalse(grants.has(member, crates, second.id, Marketplace.BUILTBYBIT))
        grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT)
        assertTrue(grants.has(member, crates, second.id, Marketplace.BUILTBYBIT))
        assertFalse(grants.has(member, tags, foreign.id, Marketplace.BUILTBYBIT))
        assertFalse(grants.has(777L, crates, first.id, Marketplace.BUILTBYBIT))
    }

    @Test
    fun `a review grant never opens an asset locked to another marketplace, a staff product grant opens both`() = runBlocking {
        val crates = fixture.product("crates")
        val bbb = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.BUILTBYBIT)
        val polymart = fixture.asset(crates, AssetAccess.REVIEW_LOCKED, Marketplace.POLYMART)

        grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT)

        assertTrue(grants.has(member, crates, bbb.id, Marketplace.BUILTBYBIT))
        assertFalse(grants.has(member, crates, polymart.id, Marketplace.POLYMART))
        assertIs<GrantResult.Granted>(grants.grantStaff(fixture.staff, fixture.reason, member, crates, null))
        assertTrue(grants.has(member, crates, bbb.id, Marketplace.BUILTBYBIT))
        assertTrue(grants.has(member, crates, polymart.id, Marketplace.POLYMART))
        assertEquals(GrantResult.AlreadyGranted, grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT))
        assertEquals(2, grants.search(GrantFilter(memberDiscordId = member)).size)
    }

    @Test
    fun `a review grant is audited by the verify system actor and names the member only by subject`() = runBlocking {
        val crates = fixture.product()

        grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT)

        val entry = fixture.history(0L).single()
        assertEquals("asset.unlock", entry.action.value)
        assertEquals(Actor.System("verify"), entry.actor)
        val values = checkNotNull(entry.after).values
        assertEquals("BUILTBYBIT", values["marketplace"])
        assertEquals("MARKETPLACE_REVIEW", values["source"])
        assertFalse(member.toString() in values.values.filterNotNull().joinToString(" "))
    }

    @Test
    fun `a grant row holds only the planned columns and no review is stored or read`() = runBlocking {
        val crates = fixture.product()
        val reviews = count("SELECT count(*) FROM reviews")

        grants.grantFromReview(member, crates, Marketplace.BUILTBYBIT)

        val columns = runBlocking {
            fixture.database.transaction {
                exec("SELECT column_name FROM information_schema.columns WHERE table_name = 'asset_unlock_grants' ORDER BY column_name") {
                    buildList { while (it.next()) add(it.getString(1)) }
                }.orEmpty()
            }
        }
        assertEquals(
            listOf(
                "asset_id", "granted_at", "granted_by", "id", "marketplace", "member_discord_id", "product_id",
                "reason", "revoke_reason", "revoked_at", "revoked_by", "source",
            ),
            columns,
        )
        assertEquals(reviews, count("SELECT count(*) FROM reviews"))
    }
}
