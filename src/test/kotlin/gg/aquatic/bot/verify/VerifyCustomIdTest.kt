package gg.aquatic.bot.verify

import gg.aquatic.bot.product.Marketplace
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VerifyCustomIdTest {
    @Test
    fun `the ids the bot builds parse back to their action`() {
        assertEquals(VerifyCustomId.Action.Claim(Marketplace.SPIGOTMC), VerifyCustomId.parse(VerifyCustomId.claim(Marketplace.SPIGOTMC)))
        assertEquals(VerifyCustomId.Action.Approve(42), VerifyCustomId.parse(VerifyCustomId.approve(42)))
        assertEquals(VerifyCustomId.Action.Deny(999_999_999_999_999_999), VerifyCustomId.parse("verify:deny:999999999999999999"))
    }

    @Test
    fun `a forged id parses to nothing`() {
        listOf(
            "verify:approve:0",
            "verify:approve:-5",
            "verify:approve:1234567890123456789",
            "verify:approve:+5",
            "verify:approve:5:6",
            "verify:approve",
            "verify:approve:",
            "verify:grant:5",
            "verify:claim:STEAM",
            "verify:claim:builtbybit",
            "verify:claim:5",
            "ticket:approve:5",
            "",
        ).forEach { assertNull(VerifyCustomId.parse(it), "'$it'") }
    }
}
