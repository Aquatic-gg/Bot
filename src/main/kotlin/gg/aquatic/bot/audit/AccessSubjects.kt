package gg.aquatic.bot.audit

import org.jetbrains.exposed.v1.jdbc.JdbcTransaction

/** Existing pseudonyms at read time. Erasure may unlink either person before the audit writer runs. */
class AccessSubjects private constructor(val actor: Long?, val affected: Long?) {
    internal companion object {
        fun read(tx: JdbcTransaction, actorId: Long?, memberId: Long?): AccessSubjects = tx.run {
            val actor = actorId?.let { Subjects.idOf(this, it) }
            AccessSubjects(actor, memberId?.let { Subjects.existing(this, it) })
        }
    }
}
