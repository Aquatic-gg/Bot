package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.discord.MemberModeration
import gg.aquatic.bot.discord.ModerationResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The punishment policy of `/punish` and `/pardon`, shared by the commands and the API so a rule cannot differ between them. */
class PunishmentService(
    private val store: PunishmentStore,
    private val moderation: MemberModeration,
) {
    private val timeoutLocks = Array(256) { Mutex() }

    sealed interface Outcome {
        data class Refused(val refusal: PunishRefusal) : Outcome

        /** [discord] reports the guild timeout update, or null when no mute changed. */
        data class Stored(val result: PunishResult, val discord: ModerationResult?) : Outcome
    }

    /** The first rule the punishment breaks, or null when it may be imposed. */
    fun check(staffId: Long, userId: Long, type: PunishmentType, duration: Duration?, standing: PunishStanding): PunishRefusal? {
        if (standing.targetIsBot) return PunishRefusal.BOT
        if (userId == staffId) return PunishRefusal.SELF
        if (standing.targetIsAdmin) return PunishRefusal.ADMINISTRATOR
        if (standing.targetIsStaff && !standing.invokerIsAdmin) return PunishRefusal.STAFF_NEEDS_ADMIN
        if (type != PunishmentType.MUTE) return null
        if (duration == null) return PunishRefusal.MUTE_NEEDS_DURATION
        if (duration > MemberModeration.MAX_TIMEOUT) return PunishRefusal.MUTE_TOO_LONG
        if (!standing.targetInGuild) return PunishRefusal.MUTE_NOT_IN_GUILD
        if (!standing.invokerOutranks) return PunishRefusal.MUTE_INVOKER_RANK
        if (!standing.botOutranks) return PunishRefusal.MUTE_BOT_RANK
        return null
    }

    /** Checks, stores and audits the punishment, then times a stored mute out; a timeout Discord refuses leaves the record in place. */
    suspend fun punish(actor: Actor.Staff, reason: Reason, request: PunishmentRequest, standing: PunishStanding): Outcome {
        check(actor.discordUserId, request.userId, request.type, request.duration, standing)?.let { return Outcome.Refused(it) }
        val result = store.create(actor, reason, request)
        if (result !is PunishResult.Created || request.type != PunishmentType.MUTE) return Outcome.Stored(result, null)
        val timeout = syncTimeout(request.userId, "Staff mute, punishment #${result.punishment.id}")
        return Outcome.Stored(result, timeout)
    }

    /** A pardon only lifts the guild timeout if no other mute is active. */
    suspend fun pardon(actor: Actor.Staff, reason: Reason, punishmentId: Long): Outcome.Stored {
        val result = store.pardon(actor, reason, punishmentId)
        if (result !is PunishResult.Pardoned || result.punishment.type != PunishmentType.MUTE) return Outcome.Stored(result, null)
        return Outcome.Stored(result, syncTimeout(result.punishment.userId, "Staff pardon, punishment #$punishmentId"))
    }

    // Both entry points share this service. A disconnected caller must not drop a committed update
    // waiting behind an older Discord request. Read only once that request has finished.
    private suspend fun syncTimeout(userId: Long, reason: String): ModerationResult = withContext(NonCancellable) {
        val lock = timeoutLocks[Math.floorMod(userId.hashCode(), timeoutLocks.size)]
        lock.withLock {
            withTimeoutOrNull(30.seconds) {
                val remaining = try {
                    store.remainingMute(userId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@withTimeoutOrNull ModerationResult.Denied("could not check active mutes")
                }
                if (remaining == null) moderation.clearTimeout(userId, reason)
                else moderation.timeout(userId, remaining.coerceAtMost(MemberModeration.MAX_TIMEOUT), reason)
            } ?: ModerationResult.Denied("the timeout update did not finish in time")
        }
    }
}
