package gg.aquatic.bot.testkit

import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.discord.DirectMessages
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Direct messages in memory: every attempt is recorded, and [results] overrides the answer for one user (default Sent). */
class FakeDirectMessages : DirectMessages {
    val attempts = CopyOnWriteArrayList<Pair<Long, String>>()
    val results = ConcurrentHashMap<Long, DirectMessageResult>()

    override suspend fun send(userId: Long, text: String): DirectMessageResult {
        attempts += userId to text
        return results[userId] ?: DirectMessageResult.Sent
    }

    fun to(userId: Long): List<String> = attempts.filter { it.first == userId }.map { it.second }
}
