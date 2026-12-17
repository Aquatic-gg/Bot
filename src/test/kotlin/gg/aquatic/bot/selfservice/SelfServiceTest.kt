package gg.aquatic.bot.selfservice

import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.health.HealthReport
import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.interactions.commands.build.Commands
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelfServiceTest {
    @Test
    fun `command overview follows registered commands and member permissions`() {
        val member = mockk<Member>()
        val visible = Commands.slash("help", "Support")
        val staff = StaffGate.restrict(Commands.slash("lookup", "Staff only"))
        every { member.hasPermission(setOf(Permission.MANAGE_SERVER)) } returns false
        val list = SelfService.overview(listOf(visible, staff), member)
        assertContains(list, "/help")
        assertFalse("Staff only" in list)
        every { member.hasPermission(setOf(Permission.MANAGE_SERVER)) } returns true
        assertContains(SelfService.overview(listOf(visible, staff), member), "/lookup")
        assertFalse("/help" in SelfService.overview(listOf(staff), member))
    }

    @Test
    fun `a long overview stays within the Discord text limit`() {
        val commands = List(100) { Commands.slash("test$it", "a".repeat(100)) }
        val text = SelfService.overview(commands, mockk())
        assertContains(text, "More commands")
        assertTrue(text.length <= 4000)
    }

    @Test
    fun `degraded service does not identify failed probes`() {
        val degraded = SelfService.status(HealthReport(listOf("internal-host", "postgres")))
        assertContains(degraded, "unavailable")
        assertFalse("internal-host" in degraded || "postgres" in degraded)
        assertContains(SelfService.status(HealthReport(emptyList())), "operational")
    }
}
