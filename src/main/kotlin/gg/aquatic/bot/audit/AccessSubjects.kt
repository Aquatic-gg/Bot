package gg.aquatic.bot.audit

import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll

/** Existing pseudonyms at read time. Erasure may unlink either person before the audit writer runs. */
class AccessSubjects private constructor(val actor: Long?, val affected: Long?) {
    internal companion object {
        fun read(tx: JdbcTransaction, actorId: Long?, memberId: Long?): AccessSubjects = tx.run {
            val ids = listOfNotNull(actorId, memberId)
            if (ids.isEmpty()) return@run AccessSubjects(null, null)
            val subjects = SubjectTable.selectAll().where { SubjectTable.discordUserId inList ids }
                .associate { it[SubjectTable.discordUserId] to it[SubjectTable.id] }
            AccessSubjects(subjects[actorId], subjects[memberId])
        }
    }
}
