package gg.aquatic.bot.verify.review

import gg.aquatic.bot.product.Marketplace
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.SelfMember
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import net.dv8tion.jda.api.requests.ErrorResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReviewChannelCheckTest {
    private val channel = mockk<TextChannel>()
    private val bot = mockk<SelfMember>()
    private val everyone = mockk<Role>()
    private val guild = mockk<Guild>()

    private fun channel(botHas: Set<Permission>, everyoneViews: Boolean): JdaReviewChannel {
        every { guild.getTextChannelById(5L) } returns channel
        every { guild.selfMember } returns bot
        every { guild.publicRole } returns everyone
        JdaReviewChannel.REQUIRED.forEach { every { bot.hasPermission(channel, it) } returns (it in botHas) }
        every { everyone.hasPermission(channel, Permission.VIEW_CHANNEL) } returns everyoneViews
        return JdaReviewChannel(5L) { guild }
    }

    @Test
    fun `a channel the bot can write to and everyone cannot see is fit`() = runTest {
        assertEquals(emptyList(), channel(JdaReviewChannel.REQUIRED.toSet(), everyoneViews = false).problems())
    }

    @Test
    fun `a channel everyone can see is a problem, so staff flags and proofs stay unposted`() = runTest {
        assertEquals(listOf("@everyone can view the review channel"), channel(JdaReviewChannel.REQUIRED.toSet(), everyoneViews = true).problems())
    }

    @Test
    fun `a permission lost after checking the channel makes the reminder safe to retry`() = runTest {
        val checked = CheckedReviewChannel(channel(JdaReviewChannel.REQUIRED.toSet(), everyoneViews = false))
        val text = ReviewText.reminder(7L)
        every { channel.sendMessage(text) } throws mockk<InsufficientPermissionException>()
        assertFailsWith<ReviewChannelUnavailable> { checked.postReminder(7L) }

        for (error in listOf(ErrorResponse.MISSING_PERMISSIONS, ErrorResponse.MISSING_ACCESS)) {
            val refusal = mockk<ErrorResponseException>()
            every { refusal.errorResponse } returns error
            every { channel.sendMessage(text) } throws refusal
            assertFailsWith<ReviewChannelUnavailable> { checked.postReminder(7L) }
        }
        every { channel.sendMessage(text) } throws IllegalStateException("unknown outcome")
        assertFailsWith<IllegalStateException> { checked.postReminder(7L) }
    }

    @Test
    fun `each missing permission of the bot is named`() = runTest {
        val problems = channel(setOf(Permission.VIEW_CHANNEL), everyoneViews = false).problems()

        assertEquals(2, problems.size)
        assertTrue(problems.all { it.startsWith("missing ") && it.endsWith(" on the review channel") })
    }

    @Test
    fun `a missing channel and a missing guild are problems`() = runTest {
        every { guild.getTextChannelById(5L) } returns null

        assertEquals(1, JdaReviewChannel(5L) { guild }.problems().size)
        assertEquals(1, JdaReviewChannel(5L) { null }.problems().size)
    }

    @Test
    fun `a review card pings nobody whatever the member typed and carries the two buttons of its review`() {
        val card = ReviewCard(
            7, 99L, Marketplace.BUILTBYBIT, "Crates", "42-7", "@everyone <@&1> **hi**",
            Proof("p.png", "image/png", 10, "https://cdn.discordapp.com/a/b/p.png"),
        )

        val data = JdaReviewChannel.reviewData(card)

        assertEquals(emptySet(), data.allowedMentions.toSet())
        val buttons = data.components.filterIsInstance<ActionRow>().single().components.filterIsInstance<Button>()
        assertEquals(listOf("verify:approve:7", "verify:deny:7"), buttons.map { it.customId })
        assertTrue(data.embeds.single().fields.single { it.name == "Note" }.value!!.contains("\\*\\*hi\\*\\*"))
    }
}
