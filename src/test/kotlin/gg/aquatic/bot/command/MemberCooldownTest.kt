package gg.aquatic.bot.command

import kotlin.test.Test
import kotlin.test.assertEquals

class MemberCooldownTest {
    private var now = 0L
    private val cooldown = MemberCooldown(10_000) { now }

    @Test
    fun `the first action is admitted and a second one inside the window is told how long to wait`() {
        assertEquals(0, cooldown.admit(1))

        now = 4_000
        assertEquals(6_000, cooldown.admit(1))
        assertEquals(0, cooldown.admit(2))
    }

    @Test
    fun `a refused action does not extend the window`() {
        cooldown.admit(1)
        now = 9_000
        cooldown.admit(1)

        now = 10_000
        assertEquals(0, cooldown.admit(1))
    }
}
