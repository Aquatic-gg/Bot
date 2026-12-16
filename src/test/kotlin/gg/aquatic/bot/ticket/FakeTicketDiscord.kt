package gg.aquatic.bot.ticket

/** In-memory [TicketDiscord] that records what was asked of it and answers from fields the test sets. */
class FakeTicketDiscord : TicketDiscord {
    data class Posted(val threadId: Long, val text: String, val pingUserId: Long?)

    data class Dm(val userId: Long, val message: DmMessage)

    var problems: List<String> = emptyList()
    var openerAdded = true
    var dmResult = DmResult.Delivered
    var createFailure: Exception? = null
    var openingFailure: Exception? = null
    var history = ThreadHistory(emptyList(), truncated = false)
    val existing = mutableSetOf<Long>()

    val created = mutableListOf<Pair<String, Long>>()
    val openings = mutableListOf<Pair<Long, OpeningMessage>>()
    val posts = mutableListOf<Posted>()
    val dms = mutableListOf<Dm>()
    val archived = mutableListOf<Long>()
    val panels = mutableListOf<String>()
    var dmFailure: Exception? = null

    private var nextThread = FIRST_THREAD

    override suspend fun channelProblems(): List<String> = problems

    override suspend fun createThread(name: String, openerId: Long): ThreadCreation {
        createFailure?.let { throw it }
        val id = nextThread++
        created += name to openerId
        existing += id
        return ThreadCreation(id, openerAdded)
    }

    override suspend fun postPanel(text: String) {
        panels += text
    }

    override suspend fun postOpening(threadId: Long, message: OpeningMessage) {
        openingFailure?.let { throw it }
        openings += threadId to message
    }

    var onPost: suspend () -> Unit = {}

    override suspend fun post(threadId: Long, text: String, pingUserId: Long?) {
        onPost()
        posts += Posted(threadId, text, pingUserId)
    }

    override suspend fun history(threadId: Long, max: Int): ThreadHistory = history

    override suspend fun dm(userId: Long, message: DmMessage): DmResult {
        dmFailure?.let { throw it }
        dms += Dm(userId, message)
        return dmResult
    }

    var beforeArchive: suspend () -> Unit = {}

    override suspend fun lockAndArchive(threadId: Long) {
        beforeArchive()
        archived += threadId
    }

    override suspend fun exists(threadId: Long): Boolean = threadId in existing

    private companion object {
        const val FIRST_THREAD = 9_000_000_000L
    }
}
