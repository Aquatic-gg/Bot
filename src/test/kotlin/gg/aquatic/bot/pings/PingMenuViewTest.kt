package gg.aquatic.bot.pings

import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PingMenuViewTest {
    @Test
    fun `the menu lists every choice with the held ones ticked and mentions nobody`() {
        val data = PingMenuView.create(PingMenuState.Open(listOf(PingChoice(10, "Crates"), PingChoice(20, "Weather")), setOf(20)))

        val menu = (data.components.single() as ActionRow).components.single() as StringSelectMenu
        assertEquals(PingMenuView.SELECT_ID, menu.customId)
        assertEquals(listOf("10" to false, "20" to true), menu.options.map { it.value to it.isDefault })
        assertEquals(0, menu.minValues)
        assertEquals(2, menu.maxValues)
        assertTrue(data.mentionedUsers.isEmpty() && data.mentionedRoles.isEmpty())
    }

    @Test
    fun `a state without a usable menu carries no components`() {
        assertTrue(PingMenuView.create(PingMenuState.NoPings).components.isEmpty())
        assertTrue(PingMenuView.create(PingMenuState.Unavailable).components.isEmpty())
    }

    @Test
    fun `a product name cannot turn into mentions or formatting in the answer`() {
        val text = PingMenuView.describe(PingOutcome.Changed(listOf("**@everyone**"), emptyList(), emptyList(), false))

        assertEquals("You will be pinged for \\*\\*@everyone\\*\\*.", text)
    }
}
