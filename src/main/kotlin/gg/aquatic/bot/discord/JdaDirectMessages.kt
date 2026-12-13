package gg.aquatic.bot.discord

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.reconcile.RoleChangeLimiter
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse

/**
 * [DirectMessages] over JDA, awaited so no thread blocks on Discord. Sends are paced by [limiter], an instance of its
 * own so a burst of notices never eats the budget of role changes. [jda] is read per call because the connection is
 * made after the application is composed. Mentions are switched off: a message never pings anyone.
 */
class JdaDirectMessages(
    private val jda: () -> JDA?,
    private val limiter: RoleChangeLimiter = RoleChangeLimiter(),
) : DirectMessages {
    override suspend fun send(userId: Long, text: String): DirectMessageResult {
        val client = jda() ?: return DirectMessageResult.Failed("the bot is not connected")
        return try {
            limiter.acquire()
            val channel = client.openPrivateChannelById(userId).await()
            channel.sendMessage(text).setAllowedMentions(emptySet()).await()
            DirectMessageResult.Sent
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            map(failure)
        }
    }

    internal companion object {
        fun map(failure: Throwable): DirectMessageResult = when {
            failure is ErrorResponseException && failure.errorResponse == ErrorResponse.CANNOT_SEND_TO_USER -> DirectMessageResult.Closed
            failure is ErrorResponseException -> DirectMessageResult.Failed("Discord answered ${failure.errorResponse.name} (${failure.errorCode})")
            else -> DirectMessageResult.Failed(failure.javaClass.simpleName)
        }
    }
}
