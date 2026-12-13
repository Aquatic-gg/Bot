package gg.aquatic.bot.verify

import gg.aquatic.bot.marketplace.ClaimPrompt
import gg.aquatic.bot.product.Marketplace
import net.dv8tion.jda.api.components.label.Label
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClaimModalTest {
    private fun fields(prompt: ClaimPrompt, marketplace: Marketplace = Marketplace.BUILTBYBIT) =
        ClaimModal.build(marketplace, prompt).components.filterIsInstance<Label>()

    @Test
    fun `a prompt with an account label gives two required inputs bounded by the prompt's maxima`() {
        val labels = fields(ClaimPrompt("PayPal transaction id", 40, "Spigot username", 30), Marketplace.SPIGOTMC)
        val inputs = labels.map { it.child.asTextInput() }

        assertEquals(listOf("PayPal transaction id", "Spigot username"), labels.map { it.label })
        assertEquals(listOf(ClaimModal.FIELD_PROOF, ClaimModal.FIELD_ACCOUNT), inputs.map { it.customId })
        assertEquals(listOf(40, 30), inputs.map { it.maxLength })
        assertTrue(inputs.all { it.isRequired })
    }

    @Test
    fun `a prompt without an account label gives a single input`() {
        val inputs = fields(ClaimPrompt("Buyer id", 20)).map { it.child.asTextInput() }

        assertEquals(listOf(ClaimModal.FIELD_PROOF), inputs.map { it.customId })
        assertEquals(listOf(20), inputs.map { it.maxLength })
    }

    @Test
    fun `the modal carries the id of its marketplace`() {
        assertEquals("verify:claim:SPIGOTMC", ClaimModal.build(Marketplace.SPIGOTMC, ClaimPrompt("Id", 10)).id)
    }
}
