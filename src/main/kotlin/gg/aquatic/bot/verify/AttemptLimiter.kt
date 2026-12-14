package gg.aquatic.bot.verify

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Keeps a stranger from guessing buyer or transaction ids through `/verify`: [FAILURE_LIMIT] failed claims within
 * [WINDOW] lock a member out, a lookup starts at most every [COOLDOWN], and one lookup per member runs at a time. State is
 * in memory, so a restart forgets it, and a full table refuses a member it does not know yet instead of letting them through.
 */
class AttemptLimiter(
    private val clock: Clock,
    private val maxUsers: Int = MAX_USERS,
) {
    private data class State(val failures: List<Instant> = emptyList(), val lastLookup: Instant? = null, val inFlight: Boolean = false)

    private val states = ConcurrentHashMap<Long, State>()
    private val newUserLock = ReentrantLock()

    /** Lets [user] start a lookup when nothing blocks it, and counts it as running until [release]. */
    fun admit(user: Long): Admission {
        val now = clock.instant()
        if (!states.containsKey(user)) {
            val roomy = newUserLock.withLock {
                if (states.size >= maxUsers) prune(now)
                states.size < maxUsers || states.containsKey(user)
            }
            if (!roomy) return Admission.Full
        }
        var verdict: Admission = Admission.Admitted
        states.compute(user) { _, current ->
            val state = current ?: State()
            val recent = state.failures.filter { Duration.between(it, now) < WINDOW }
            val lastLookup = state.lastLookup
            verdict = when {
                recent.size >= FAILURE_LIMIT -> Admission.LockedOut(WINDOW.minus(Duration.between(recent.first(), now)))
                state.inFlight -> Admission.Busy
                lastLookup != null && Duration.between(lastLookup, now) < COOLDOWN -> Admission.Cooling(COOLDOWN.minus(Duration.between(lastLookup, now)))
                else -> Admission.Admitted
            }
            if (verdict == Admission.Admitted) State(recent, now, inFlight = true) else state.copy(failures = recent)
        }
        return verdict
    }

    /** Ends the lookup [admit] started. */
    fun release(user: Long) {
        states.computeIfPresent(user) { _, state -> state.copy(inFlight = false) }
    }

    /** The wait before [user] may try again when they are locked out, for a path that is not a lookup; null otherwise. */
    fun lockedOut(user: Long): Duration? {
        val now = clock.instant()
        val recent = states[user]?.failures?.filter { Duration.between(it, now) < WINDOW }.orEmpty()
        return if (recent.size >= FAILURE_LIMIT) WINDOW.minus(Duration.between(recent.first(), now)) else null
    }

    /** Counts a failed claim of [user]; true when it is the one that locks them out. */
    fun fail(user: Long): Boolean {
        val now = clock.instant()
        if (!states.containsKey(user)) {
            val roomy = newUserLock.withLock {
                if (states.size >= maxUsers) prune(now)
                states.size < maxUsers
            }
            if (!roomy) return false
        }
        var lockedNow = false
        states.compute(user) { _, current ->
            val state = current ?: State()
            val recent = (state.failures.filter { Duration.between(it, now) < WINDOW } + now).takeLast(FAILURE_LIMIT)
            lockedNow = recent.size >= FAILURE_LIMIT && state.failures.filter { Duration.between(it, now) < WINDOW }.size < FAILURE_LIMIT
            state.copy(failures = recent)
        }
        return lockedNow
    }

    private fun prune(now: Instant) {
        states.entries.removeIf { (_, state) ->
            !state.inFlight &&
                state.failures.none { Duration.between(it, now) < WINDOW } &&
                (state.lastLookup == null || Duration.between(state.lastLookup, now) >= COOLDOWN)
        }
    }

    companion object {
        const val FAILURE_LIMIT = 5
        const val MAX_USERS = 10_000
        val WINDOW: Duration = Duration.ofMinutes(60)
        val COOLDOWN: Duration = Duration.ofSeconds(15)
    }
}
