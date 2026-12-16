package gg.aquatic.bot.privacy

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.util.HexFormat

/** Covers delayed access denials and transcripts imported when old threads close. */
internal object ErasureCutoffTable : Table("erasure_cutoffs") {
    val digest = varchar("digest", 64)
    val erasedAt = timestampWithTimeZone("erased_at")

    override val primaryKey = PrimaryKey(digest)

    fun authorKey(userId: Long): String {
        val hash = MessageDigest.getInstance("SHA-256").digest("author:$userId".encodeToByteArray())
        return HexFormat.of().formatHex(hash)
    }

    fun erasedThrough(tx: JdbcTransaction, userIds: Collection<Long>): Map<Long, Instant> = tx.run {
        val ids = userIds.associateBy(::authorKey)
        if (ids.isEmpty()) return@run emptyMap()
        selectAll().where { digest inList ids.keys }.associate { ids.getValue(it[digest]) to it[erasedAt].toInstant() }
    }

    fun remember(tx: JdbcTransaction, userId: Long, now: OffsetDateTime) = tx.run {
        upsert {
            it[digest] = authorKey(userId)
            it[erasedAt] = now
        }
    }

    fun purge(tx: JdbcTransaction, now: OffsetDateTime) {
        tx.exec(
            """
            DELETE FROM erasure_cutoffs c WHERE c.erased_at < ? AND NOT EXISTS (
                SELECT 1 FROM tickets t WHERE t.opened_at <= c.erased_at
                AND (t.status <> 'CLOSED' OR t.transcript_state = 'PENDING')
            )
            """.trimIndent(),
            listOf(JavaOffsetDateTimeColumnType() to now.minusDays(1)),
        )
    }
}
