package gg.aquatic.bot.pings

import gg.aquatic.bot.command.MemberCooldown
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reconcile.FakeGuildRoleGateway
import gg.aquatic.bot.reconcile.RoleChangeLimiter
import gg.aquatic.bot.reconcile.RoleChangeResult
import gg.aquatic.bot.showcase.ShowcaseFixtures.product
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PingRolesTest {
    private val user = 5L
    private val other = 900L
    private var now = 0L
    private var registry: List<Product> = listOf(
        product(1, "Crates", pingRoleId = 10),
        product(2, "Weather", pingRoleId = 20),
        product(3, "Plain"),
    )
    private val gateway = FakeGuildRoleGateway(mapOf(user to setOf(other)))
    private val roles = PingRoles({ registry }, gateway, RoleChangeLimiter(), MemberCooldown(10_000) { now })

    private fun held() = gateway.members.getValue(user)

    private suspend fun open() = roles.menu(user) as PingMenuState.Open

    @Test
    fun `the menu offers the ping roles of active products, ticked for the ones the member holds`() = runTest {
        gateway.members[user] = setOf(other, 20)
        registry = registry + product(4, "Old", status = ProductStatus.ARCHIVED, pingRoleId = 30)

        val menu = open()

        assertEquals(listOf(PingChoice(10, "Crates"), PingChoice(20, "Weather")), menu.choices)
        assertEquals(setOf(20L), menu.held)
    }

    @Test
    fun `opting in adds the role and opting out removes it, leaving other roles alone`() = runTest {
        assertEquals(PingOutcome.Changed(listOf("Crates"), emptyList(), emptyList(), false), roles.apply(user, listOf("10", "20"), listOf("10")))
        assertEquals(setOf(other, 10L), held())

        now = 20_000
        assertEquals(PingOutcome.Changed(emptyList(), listOf("Crates"), emptyList(), false), roles.apply(user, listOf("10", "20"), emptyList()))
        assertEquals(setOf(other), held())
    }

    @Test
    fun `a member holding only some of the roles gets just the difference`() = runTest {
        gateway.members[user] = setOf(other, 10)

        val outcome = roles.apply(user, listOf("10", "20"), listOf("10", "20"))

        assertEquals(PingOutcome.Changed(listOf("Weather"), emptyList(), emptyList(), false), outcome)
        assertEquals(listOf("add $user 20"), gateway.changes())
    }

    @Test
    fun `a ping role that gained a dangerous permission is not handed out and the member is told`() = runTest {
        gateway.dangerous += 10L

        val outcome = roles.apply(user, listOf("10", "20"), listOf("10", "20"))

        assertEquals(PingOutcome.Changed(listOf("Weather"), emptyList(), emptyList(), false, listOf("Crates")), outcome)
        assertEquals(setOf(other, 20L), held())
        assertEquals(listOf("add $user 20"), gateway.changes())
    }

    @Test
    fun `a dangerous ping role alone is reported and nothing is changed`() = runTest {
        gateway.dangerous += 10L

        val outcome = roles.apply(user, listOf("10"), listOf("10"))

        assertEquals(PingOutcome.Changed(emptyList(), emptyList(), emptyList(), false, listOf("Crates")), outcome)
        assertEquals(emptyList(), gateway.changes())
    }

    @Test
    fun `a forged value or a role the menu did not offer changes nothing and is reported`() = runTest {
        gateway.members[user] = setOf(other, 20)

        val outcome = roles.apply(user, listOf("10"), listOf("900", "20", "-1", "abc", "30"))

        assertEquals(PingOutcome.Unchanged(true), outcome)
        assertEquals(emptyList(), gateway.changes())
        assertEquals(setOf(other, 20L), held())
    }

    @Test
    fun `a product archived or stripped of its ping role after the menu was shown is not touched`() = runTest {
        gateway.members[user] = setOf(other, 10, 20)
        registry = listOf(product(1, "Crates", status = ProductStatus.ARCHIVED, pingRoleId = 10), product(2, "Weather"))

        assertEquals(PingOutcome.NoPings, roles.apply(user, listOf("10", "20"), emptyList()))
        assertEquals(PingMenuState.NoPings, roles.menu(user))
        assertEquals(setOf(other, 10L, 20L), held())
    }

    @Test
    fun `one role gone from the registry is ignored while the other still changes`() = runTest {
        registry = listOf(product(1, "Crates", status = ProductStatus.ARCHIVED, pingRoleId = 10), product(2, "Weather", pingRoleId = 20))

        val outcome = roles.apply(user, listOf("10", "20"), listOf("10", "20"))

        assertEquals(PingOutcome.Changed(listOf("Weather"), emptyList(), emptyList(), true), outcome)
        assertEquals(setOf(other, 20L), held())
    }

    @Test
    fun `a second change inside the cooldown is refused and made nothing`() = runTest {
        roles.apply(user, listOf("10"), listOf("10"))
        now = 3_500

        assertEquals(PingOutcome.Cooldown(7), roles.apply(user, listOf("10"), emptyList()))
        assertEquals(setOf(other, 10L), held())

        now = 10_000
        assertEquals(PingOutcome.Changed(emptyList(), listOf("Crates"), emptyList(), false), roles.apply(user, listOf("10"), emptyList()))
    }

    @Test
    fun `a Discord refusal is reported per product and the rest still applies`() = runTest {
        gateway.results["add $user 10"] = RoleChangeResult.Denied("role above the bot")

        val outcome = roles.apply(user, listOf("10", "20"), listOf("10", "20"))

        assertEquals(PingOutcome.Changed(listOf("Weather"), emptyList(), listOf("Crates"), false), outcome)
        assertEquals(setOf(other, 20L), held())
    }

    @Test
    fun `an unreadable guild changes nothing and a member who left is told so`() = runTest {
        gateway.failingReads += user
        assertEquals(PingOutcome.Unavailable, roles.apply(user, listOf("10"), listOf("10")))
        assertEquals(PingMenuState.Unavailable, roles.menu(user))
        assertEquals(emptyList(), gateway.changes())

        assertEquals(PingOutcome.NotMember, roles.apply(77, listOf("10"), listOf("10")))
        assertEquals(PingMenuState.NotMember, roles.menu(77))
    }

    @Test
    fun `a failing registry read reaches the caller instead of changing roles`() = runTest {
        val broken = PingRoles({ error("database down") }, gateway, RoleChangeLimiter())

        assertFailsWith<IllegalStateException> { broken.apply(user, listOf("10"), listOf("10")) }
        assertEquals(emptyList(), gateway.changes())
    }

    @Test
    fun `at most 25 products are offered and two products sharing a role count once`() = runTest {
        registry = (1L..30L).map { product(it, "P%02d".format(it), pingRoleId = 100 + it) } + product(99, "Twin", pingRoleId = 101)

        val menu = open()

        assertEquals(25, menu.choices.size)
        assertEquals(25, menu.choices.map { it.roleId }.distinct().size)
    }
}
