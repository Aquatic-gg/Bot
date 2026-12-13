package gg.aquatic.bot.showcase

class InMemoryShowcaseMessageStore : ShowcaseMessageStore {
    private val rows = linkedMapOf<String, ShowcaseMessage>()

    override suspend fun all(): List<ShowcaseMessage> = rows.values.toList()

    override suspend fun find(slot: String): ShowcaseMessage? = rows[slot]

    override suspend fun save(message: ShowcaseMessage) {
        rows[message.slot] = message
    }

    override suspend fun remove(slot: String) {
        rows.remove(slot)
    }
}
