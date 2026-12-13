package gg.aquatic.bot.testkit

import gg.aquatic.bot.discord.ButtonMessages
import gg.aquatic.bot.discord.DirectButton
import gg.aquatic.bot.discord.DirectMessageResult
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Direct messages with buttons in memory: every attempt is recorded, and [results] overrides the answer for one user (default Sent). */
class FakeButtonMessages : ButtonMessages {
    class Attempt(val userId: Long, val text: String, val buttons: List<DirectButton>)

    val attempts = CopyOnWriteArrayList<Attempt>()
    val results = ConcurrentHashMap<Long, DirectMessageResult>()

    override suspend fun send(userId: Long, text: String, buttons: List<DirectButton>): DirectMessageResult {
        attempts += Attempt(userId, text, buttons)
        return results[userId] ?: DirectMessageResult.Sent
    }

    fun to(userId: Long): List<Attempt> = attempts.filter { it.userId == userId }
}
