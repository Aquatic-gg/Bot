package gg.aquatic.bot.ticket

/**
 * Every Discord side effect of the tickets, so the logic runs against a fake. Failures other than the ones named in
 * the results are thrown for the caller to log and recover from.
 */
interface TicketDiscord {
    /** Names what the bot lacks on the ticket channel; empty when it can run tickets there. */
    suspend fun channelProblems(): List<String>

    /** A private thread in the ticket channel; only the opener is added to it, staff see it through their permissions. */
    suspend fun createThread(name: String, openerId: Long): ThreadCreation

    /** Posts the message with the open button in the ticket channel; it mentions nobody. */
    suspend fun postPanel(text: String)

    /** The first message of a thread: the details, the claim and close buttons, and a ping of the support role only. */
    suspend fun postOpening(threadId: Long, message: OpeningMessage)

    /** A message from the bot; [pingUserId] is the only user it may notify. */
    suspend fun post(threadId: Long, text: String, pingUserId: Long? = null)

    suspend fun hint(threadId: Long, text: String) = post(threadId, text)

    /** The newest [max] messages of the thread, oldest first. */
    suspend fun history(threadId: Long, max: Int = MAX_HISTORY): ThreadHistory

    suspend fun dm(userId: Long, message: DmMessage): DmResult

    suspend fun lockAndArchive(threadId: Long)

    /** Whether the thread still exists, archived or not; false only when Discord does not know it any more. */
    suspend fun exists(threadId: Long): Boolean

    companion object {
        const val MAX_HISTORY = 5000
    }
}
