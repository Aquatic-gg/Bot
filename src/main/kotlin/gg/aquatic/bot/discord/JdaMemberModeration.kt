package gg.aquatic.bot.discord

import dev.minn.jda.ktx.coroutines.await
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.HierarchyException
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import java.time.Duration

/** [MemberModeration] over JDA's timeouts, awaited so no thread blocks. [guild] is read per call because the connection is made after the application is composed. */
class JdaMemberModeration(private val guild: () -> Guild?) : MemberModeration {
    override suspend fun timeout(userId: Long, duration: Duration, reason: String): ModerationResult =
        attempt { current -> current.timeoutFor(UserSnowflake.fromId(userId), duration).reason(reason).await() }

    override suspend fun clearTimeout(userId: Long, reason: String): ModerationResult =
        attempt { current -> current.removeTimeout(UserSnowflake.fromId(userId)).reason(reason).await() }

    private suspend fun attempt(request: suspend (Guild) -> Unit): ModerationResult {
        val current = guild() ?: return ModerationResult.Denied("the bot is not connected to the guild")
        return try {
            request(current)
            ModerationResult.Applied
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            ModerationResult.Denied(describe(failure))
        }
    }

    internal companion object {
        fun describe(failure: Throwable): String = when (failure) {
            is InsufficientPermissionException -> "the bot lacks the Moderate Members permission"
            is HierarchyException -> "the member's highest role is not below the bot's"
            is ErrorResponseException -> "Discord answered ${failure.errorResponse.name} (${failure.errorCode})"
            else -> failure.javaClass.simpleName
        }
    }
}
