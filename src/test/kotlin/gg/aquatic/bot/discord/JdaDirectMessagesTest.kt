package gg.aquatic.bot.discord

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class JdaDirectMessagesTest {
    private fun discord(response: ErrorResponse): ErrorResponseException {
        val failure = mockk<ErrorResponseException>()
        every { failure.errorResponse } returns response
        every { failure.errorCode } returns response.code
        return failure
    }

    @Test
    fun `a member who closed their DMs is Closed, not a failure`() {
        assertEquals(DirectMessageResult.Closed, JdaDirectMessages.map(discord(ErrorResponse.CANNOT_SEND_TO_USER)))
    }

    @Test
    fun `any other Discord refusal is Failed with the error name and no message text`() {
        val result = JdaDirectMessages.map(discord(ErrorResponse.UNKNOWN_USER))

        assertEquals(DirectMessageResult.Failed("Discord answered UNKNOWN_USER (10013)"), result)
    }

    @Test
    fun `an unexpected failure is Failed without its message`() {
        val result = JdaDirectMessages.map(IllegalStateException("token=secret-sentinel"))

        assertEquals(DirectMessageResult.Failed("IllegalStateException"), result)
    }

    @Test
    fun `calls that never answer end as Failed once the bound has passed`() = runTest {
        val result = JdaDirectMessages.bounded(GuildMemberRoles.TIMEOUT) { awaitCancellation() }

        assertTrue(assertIs<DirectMessageResult.Failed>(result).timedOut)
        assertEquals(GuildMemberRoles.TIMEOUT.inWholeMilliseconds, testScheduler.currentTime)
    }

    @Test
    fun `calls that answer in time are Sent`() = runTest {
        assertEquals(DirectMessageResult.Sent, JdaDirectMessages.bounded(GuildMemberRoles.TIMEOUT) { delay(1_000) })
    }

    @Test
    fun `without a connection nothing is sent and nothing is thrown`() = runTest {
        val result = JdaDirectMessages({ null }).send(1L, "hello")

        assertIs<DirectMessageResult.Failed>(result)
    }
}
