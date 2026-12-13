package gg.aquatic.bot.discord

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.reconcile.RoleChangeLimiter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import kotlin.time.Duration as KotlinDuration

/**
 * [DirectMessages] over JDA, awaited so no thread blocks on Discord. Sends are paced by [limiter], an instance of its
 * own so a burst of notices never eats the budget of role changes. [jda] is read per call because the connection is
 * made after the application is composed. Mentions are switched off: a message never pings anyone.
 */
class JdaDirectMessages(
    private val jda: () -> JDA?,
    private val limiter: RoleChangeLimiter = RoleChangeLimiter(),
) : DirectMessages, ButtonMessages {
    override suspend fun send(userId: Long, text: String): DirectMessageResult = send(userId, text, emptyList())

    override suspend fun send(userId: Long, text: String, buttons: List<DirectButton>): DirectMessageResult {
        val client = jda() ?: return DirectMessageResult.Failed("the bot is not connected")
        return try {
            limiter.acquire()
            bounded(GuildMemberRoles.TIMEOUT) {
                val channel = client.openPrivateChannelById(userId).await()
                val message = channel.sendMessage(text).setAllowedMentions(emptySet())
                if (buttons.isNotEmpty()) {
                    message.setComponents(ActionRow.of(buttons.map { if (it.danger) Button.danger(it.customId, it.label) else Button.success(it.customId, it.label) }))
                }
                message.await()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            map(failure)
        }
    }

    internal companion object {
        /** Runs the Discord calls of one message within [timeout]; a call that never answers is a failure, not a hung caller. */
        suspend fun bounded(timeout: KotlinDuration, calls: suspend () -> Unit): DirectMessageResult =
            if (withTimeoutOrNull(timeout) { calls() } == null) DirectMessageResult.Failed("Discord did not answer within $timeout", timedOut = true) else DirectMessageResult.Sent

        fun map(failure: Throwable): DirectMessageResult = when {
            failure is ErrorResponseException && failure.errorResponse == ErrorResponse.CANNOT_SEND_TO_USER -> DirectMessageResult.Closed
            failure is ErrorResponseException -> DirectMessageResult.Failed("Discord answered ${failure.errorResponse.name} (${failure.errorCode})")
            else -> DirectMessageResult.Failed(failure.javaClass.simpleName)
        }
    }
}
