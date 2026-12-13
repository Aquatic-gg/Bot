package gg.aquatic.bot.showcase

/**
 * The one text channel that holds the showcase, as the service needs it; [JdaShowcaseChannel] is the Discord
 * implementation and tests use a fake. Every message it sends is silent and mentions nobody.
 */
interface ShowcaseChannel {
    val channelId: Long

    /** What stops the channel from being used right now (not connected, no access, missing permission); empty when it is usable. */
    suspend fun problems(): List<String>

    /** The newest messages the bot itself posted here, at most [max] messages of the channel's history are looked at. */
    suspend fun ownMessages(max: Int): OwnMessages

    /** Posts [card] and returns the id of the new message. */
    suspend fun send(card: ShowcaseCard): Long

    suspend fun edit(messageId: Long, card: ShowcaseCard): EditResult

    /** Deletes the message; one that is already gone is not an error. */
    suspend fun delete(messageId: Long)
}
