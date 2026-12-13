package gg.aquatic.bot.discord

/** Sends a private message. An implementation never throws except for cancellation: every other outcome is a [DirectMessageResult]. */
fun interface DirectMessages {
    suspend fun send(userId: Long, text: String): DirectMessageResult
}
