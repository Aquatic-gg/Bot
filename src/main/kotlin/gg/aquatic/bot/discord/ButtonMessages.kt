package gg.aquatic.bot.discord

/** Sends a private message with buttons under it. Like [DirectMessages] it never throws except for cancellation. */
fun interface ButtonMessages {
    suspend fun send(userId: Long, text: String, buttons: List<DirectButton>): DirectMessageResult
}
