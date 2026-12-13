package gg.aquatic.bot.discord

import java.time.Duration

/** Discord-side moderation of a member. An implementation never throws except for cancellation: a refusal is a [ModerationResult.Denied]. */
interface MemberModeration {
    /** Times [userId] out for [duration], which Discord caps at [MAX_TIMEOUT]. */
    suspend fun timeout(userId: Long, duration: Duration, reason: String): ModerationResult

    /** Lifts the timeout of [userId]. */
    suspend fun clearTimeout(userId: Long, reason: String): ModerationResult

    companion object {
        val MAX_TIMEOUT: Duration = Duration.ofDays(28)
    }
}
