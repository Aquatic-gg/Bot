package gg.aquatic.bot.assets.command

import gg.aquatic.bot.assets.download.AssetDownloadService
import gg.aquatic.bot.assets.unlock.AssetUnlockService
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AssetButtonsTest {
    private val unlock = mockk<AssetUnlockService>()
    private val download = mockk<AssetDownloadService>()
    private val buttons = AssetButtons(unlock, download)

    @Test
    fun `a payload that is not a positive asset id gets the generic reply and no service runs`() = runTest {
        val hostile = listOf("abc", "dl:abc", "dl:-1", "dl:0", "dl:1:2", "1:2", "dl:", ":5", "xx:5", "dl:+5", "dl: 5", "dl:${"9".repeat(200)}", "dl:99999999999999999999", "")
        for (payload in hostile) {
            val reply = mockk<ReplyCallbackAction>()
            val event = mockk<ButtonInteractionEvent> {
                every { guild } returns mockk<Guild>()
                every { user } returns mockk<User> { every { idLong } returns 7L }
                every { reply(any<String>()) } returns reply
            }
            every { reply.setEphemeral(true) } returns reply
            every { reply.submit() } returns CompletableFuture.completedFuture(null)
            buttons.handle(event, payload)
            verify(exactly = 1) { event.reply(AssetText.GENERIC) }
            verify(exactly = 1) { reply.setEphemeral(true) }
        }
        confirmVerified(unlock, download)
    }

    @Test
    fun `only exactly dl or ck with a positive long parse`() {
        assertEquals(AssetButtons.Request(true, 12L), AssetButtons.parse("dl:12"))
        assertEquals(AssetButtons.Request(false, Long.MAX_VALUE), AssetButtons.parse("ck:${Long.MAX_VALUE}"))
        assertNull(AssetButtons.parse("dl:${Long.MAX_VALUE}0"))
        assertNull(AssetButtons.parse("dl:٣"))
        assertNull(AssetButtons.assetId("-1"))
    }
}
