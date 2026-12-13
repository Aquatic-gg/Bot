package gg.aquatic.bot.showcase

import gg.aquatic.bot.persistence.Database
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import java.time.ZoneOffset

class DatabaseShowcaseMessageStore(private val database: Database) : ShowcaseMessageStore {
    override suspend fun all(): List<ShowcaseMessage> = database.transaction {
        ShowcaseMessageTable.selectAll().orderBy(ShowcaseMessageTable.slot).map { it.toMessage() }
    }

    override suspend fun find(slot: String): ShowcaseMessage? = database.transaction {
        ShowcaseMessageTable.selectAll().where { ShowcaseMessageTable.slot eq slot }.singleOrNull()?.toMessage()
    }

    override suspend fun save(message: ShowcaseMessage) {
        database.transaction {
            ShowcaseMessageTable.upsert(ShowcaseMessageTable.slot) {
                it[slot] = message.slot
                it[channelId] = message.channelId
                it[messageId] = message.messageId
                it[contentHash] = message.contentHash
                it[updatedAt] = message.updatedAt.atOffset(ZoneOffset.UTC)
            }
        }
    }

    override suspend fun remove(slot: String) {
        database.transaction {
            ShowcaseMessageTable.deleteWhere { ShowcaseMessageTable.slot eq slot }
        }
    }

    private fun ResultRow.toMessage() = ShowcaseMessage(
        slot = this[ShowcaseMessageTable.slot],
        channelId = this[ShowcaseMessageTable.channelId],
        messageId = this[ShowcaseMessageTable.messageId],
        contentHash = this[ShowcaseMessageTable.contentHash],
        updatedAt = this[ShowcaseMessageTable.updatedAt].toInstant(),
    )
}
