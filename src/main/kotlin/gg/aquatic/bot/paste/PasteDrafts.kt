package gg.aquatic.bot.paste

import java.util.UUID
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal class PasteDrafts(private val time: TimeSource = TimeSource.Monotonic) {
    private class Draft(val token: String, val text: String, val created: TimeMark)

    private val drafts = mutableMapOf<Long, Draft>()
    private var closed = false

    @Synchronized
    fun offer(userId: Long, text: String): String? {
        purge()
        if (closed || (userId !in drafts && drafts.size >= 32)) return null
        val token = UUID.randomUUID().toString()
        drafts[userId] = Draft(token, text, time.markNow())
        return token
    }

    @Synchronized
    fun consume(userId: Long, token: String): String? {
        purge()
        val draft = drafts[userId] ?: return null
        if (draft.token != token) return null
        drafts.remove(userId)
        return draft.text
    }

    @Synchronized
    fun erase(userId: Long) {
        drafts.remove(userId)
    }

    @Synchronized
    fun purge() {
        drafts.values.removeIf { it.created.elapsedNow().inWholeSeconds >= 120 }
    }

    @Synchronized
    fun close() {
        closed = true
        drafts.clear()
    }
}
