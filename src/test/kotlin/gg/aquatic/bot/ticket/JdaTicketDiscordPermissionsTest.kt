package gg.aquatic.bot.ticket

import net.dv8tion.jda.api.Permission
import kotlin.test.Test
import kotlin.test.assertTrue

class JdaTicketDiscordPermissionsTest {
    @Test
    fun `the startup check asks for the message history that transcripts and the thread scan read`() {
        assertTrue(Permission.MESSAGE_HISTORY in JdaTicketDiscord.REQUIRED)
    }
}
