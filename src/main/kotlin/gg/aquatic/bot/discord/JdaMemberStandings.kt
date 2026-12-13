package gg.aquatic.bot.discord

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.punishment.MemberStandings
import gg.aquatic.bot.punishment.StandingLookup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import org.slf4j.LoggerFactory

/** [MemberStandings] over REST, never from a cache, each call bounded by [GuildMemberRoles.TIMEOUT]; [guild] is read per call because the connection is made after the application is composed. */
class JdaMemberStandings(private val guild: () -> Guild?) : MemberStandings {
    private val logger = LoggerFactory.getLogger(JdaMemberStandings::class.java)

    override suspend fun of(actorId: Long, targetId: Long): StandingLookup {
        val current = guild() ?: return StandingLookup.Unavailable
        return try {
            val invoker = member(current, actorId) ?: return StandingLookup.InvokerGone
            val target = member(current, targetId)
            val user = target?.user ?: withTimeoutOrNull(GuildMemberRoles.TIMEOUT) { current.jda.retrieveUserById(targetId).await() }
                ?: return unavailable(targetId, "timed out")
            StandingLookup.Found(JdaPunishStandings.of(invoker, target, user, current.selfMember))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ErrorResponseException) {
            if (failure.errorResponse == ErrorResponse.UNKNOWN_USER) StandingLookup.UnknownUser else unavailable(targetId, failure.errorResponse.name)
        } catch (failure: Exception) {
            unavailable(targetId, failure.message ?: failure.javaClass.simpleName)
        }
    }

    /** The member, or null when the user is not in the server; a timeout throws so that [of] answers Unavailable. */
    private suspend fun member(guild: Guild, id: Long): Member? {
        val fetched = try {
            withTimeoutOrNull(GuildMemberRoles.TIMEOUT) { guild.retrieveMemberById(id).useCache(false).await() }
        } catch (failure: ErrorResponseException) {
            if (failure.errorResponse == ErrorResponse.UNKNOWN_MEMBER) return null
            throw failure
        }
        return fetched ?: throw IllegalStateException("timed out reading member $id")
    }

    private fun unavailable(targetId: Long, why: String): StandingLookup {
        logger.warn("Could not read the standing for user {}: {}", targetId, why)
        return StandingLookup.Unavailable
    }
}
