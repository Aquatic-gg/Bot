package gg.aquatic.bot.ticket

import gg.aquatic.bot.privacy.ErasureCutoffTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.update

internal object TranscriptErasure {
    fun erase(tx: JdbcTransaction, subjectId: Long, userId: Long): Unit = tx.run {
        TicketTranscriptTable.deleteWhere { TicketTranscriptTable.subjectId eq subjectId }
        TranscriptPartTable.deleteWhere { authorKey eq ErasureCutoffTable.authorKey(userId) }
        TicketTable.update({ TicketTable.openerSubject eq subjectId }) {
            it[threadId] = null
            it[logLink] = null
            it[mcVersion] = "erased"
            it[pluginVersion] = "erased"
            it[serverSoftware] = "erased"
            it[transcriptState] = TranscriptState.NONE.name
        }
    }
}
