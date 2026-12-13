package gg.aquatic.bot.showcase

/** Which Discord message shows which slot. Tests replace the database implementation with an in-memory one. */
interface ShowcaseMessageStore {
    suspend fun all(): List<ShowcaseMessage>

    suspend fun find(slot: String): ShowcaseMessage?

    /** Inserts the row or replaces the one of the same slot. */
    suspend fun save(message: ShowcaseMessage)

    suspend fun remove(slot: String)
}
