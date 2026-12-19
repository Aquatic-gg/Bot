package gg.aquatic.bot.discord

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.staff.DirectoryMember
import gg.aquatic.bot.staff.MemberRoles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration as KotlinDuration

/** The one way the bot reads a member's roles: over REST, never from a cache, bounded in time, never blocking a thread. */
internal object GuildMemberRoles {
    private val logger = LoggerFactory.getLogger(GuildMemberRoles::class.java)
    internal val TIMEOUT: KotlinDuration = 10.seconds
    private const val NAME_CHUNK = 100

    suspend fun names(guild: Guild, ids: Set<Long>): Map<Long, String> =
        try {
            withTimeoutOrNull(TIMEOUT) {
                ids.chunked(NAME_CHUNK).flatMap { chunk -> guild.retrieveMembersByIds(false, *chunk.toLongArray()).await() }
                    .associate { it.idLong to it.effectiveName }
            } ?: run {
                logger.warn("Reading {} member names timed out after {}", ids.size, TIMEOUT)
                emptyMap()
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            logger.warn("Could not read {} member names: {}", ids.size, failure.javaClass.simpleName)
            emptyMap()
        }

    /** Members whose username, global name or nickname starts with [prefix], or null when Discord did not answer in time. */
    suspend fun search(guild: Guild, prefix: String, limit: Int): List<DirectoryMember>? =
        try {
            withTimeoutOrNull(TIMEOUT) {
                guild.retrieveMembersByPrefix(prefix, limit).await()
                    .filter { member ->
                        listOfNotNull(member.user.name, member.user.globalName, member.nickname)
                            .any { it.startsWith(prefix, ignoreCase = true) }
                    }
                    .map { DirectoryMember(it.idLong, it.effectiveName, it.effectiveAvatarUrl) }
            } ?: run {
                logger.warn("Searching members timed out after {}", TIMEOUT)
                null
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            logger.warn("Could not search members: {}", failure.javaClass.simpleName)
            null
        }

    suspend fun cards(guild: Guild, ids: Set<Long>): Map<Long, DirectoryMember> =
        try {
            withTimeoutOrNull(TIMEOUT) {
                ids.chunked(NAME_CHUNK).flatMap { chunk -> guild.retrieveMembersByIds(false, *chunk.toLongArray()).await() }
                    .associate { it.idLong to DirectoryMember(it.idLong, it.effectiveName, it.effectiveAvatarUrl) }
            } ?: run {
                logger.warn("Reading {} member cards timed out after {}", ids.size, TIMEOUT)
                emptyMap()
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            logger.warn("Could not read {} member cards: {}", ids.size, failure.javaClass.simpleName)
            emptyMap()
        }

    suspend fun read(guild: Guild, userId: Long): MemberRoles =
        try {
            val member = withTimeoutOrNull(TIMEOUT) {
                guild.retrieveMemberById(userId).useCache(false).await()
            }
            if (member == null) {
                logger.warn("Reading the roles of user {} timed out after {}", userId, TIMEOUT)
                MemberRoles.Unavailable
            } else {
                MemberRoles.Member(member.roles.map { it.idLong }.toSet())
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: ErrorResponseException) {
            if (failure.errorResponse == ErrorResponse.UNKNOWN_MEMBER || failure.errorResponse == ErrorResponse.UNKNOWN_USER) {
                MemberRoles.NotMember
            } else {
                logger.warn("Could not read the roles of user {}: {}", userId, failure.errorResponse)
                MemberRoles.Unavailable
            }
        } catch (failure: Exception) {
            logger.warn("Could not read the roles of user {}: {}", userId, failure.javaClass.simpleName)
            MemberRoles.Unavailable
        }
}
