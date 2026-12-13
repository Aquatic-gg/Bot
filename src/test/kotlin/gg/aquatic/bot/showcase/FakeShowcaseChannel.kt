package gg.aquatic.bot.showcase

/** A channel in memory: what was sent, edited and deleted is recorded in [calls], what stands in it in [cards]. */
class FakeShowcaseChannel(
    override val channelId: Long = CHANNEL,
    private val now: () -> Long = { 0L },
) : ShowcaseChannel {
    /** One entry per call, `send:<title>`, `edit:<id>`, `delete:<id>` or `history`. */
    val calls = mutableListOf<String>()

    /** The time of every Discord write, read from [now]. */
    val writeTimes = mutableListOf<Long>()

    var problems: List<String> = emptyList()
    var historyCut = false

    private val cards = linkedMapOf<Long, ShowcaseCard>()
    private val unmarked = mutableSetOf<Long>()
    private var nextId = 1_000L

    /** A message that stands in the channel already, as left by an earlier run; [marked] false is some other message of the bot. */
    fun seed(card: ShowcaseCard, marked: Boolean = true): Long {
        val id = nextId++
        cards[id] = card
        if (!marked) unmarked += id
        return id
    }

    fun deleteByHand(id: Long) {
        cards.remove(id)
    }

    fun cardOf(id: Long): ShowcaseCard? = cards[id]

    fun standing(): Map<Long, ShowcaseCard> = cards.toMap()

    override suspend fun problems(): List<String> = problems

    override suspend fun ownMessages(max: Int): OwnMessages {
        calls += "history"
        return OwnMessages(cards.keys.map { OwnMessage(it, it !in unmarked) }, historyCut)
    }

    override suspend fun send(card: ShowcaseCard): Long {
        calls += "send:${card.title}"
        writeTimes += now()
        val id = nextId++
        cards[id] = card
        return id
    }

    override suspend fun edit(messageId: Long, card: ShowcaseCard): EditResult {
        calls += "edit:$messageId"
        writeTimes += now()
        if (messageId !in cards) return EditResult.Missing
        cards[messageId] = card
        return EditResult.Edited
    }

    override suspend fun delete(messageId: Long) {
        calls += "delete:$messageId"
        writeTimes += now()
        cards.remove(messageId)
    }

    companion object {
        const val CHANNEL = 5_000L
    }
}
