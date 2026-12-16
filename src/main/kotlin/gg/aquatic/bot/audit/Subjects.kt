package gg.aquatic.bot.audit

import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll

/** The pseudonymous subject of a Discord user; other features store the subject id, never the Discord id. */
internal object Subjects {
    fun existing(tx: JdbcTransaction, discordUserId: Long): Long? = tx.run {
        SubjectTable.selectAll().where { SubjectTable.discordUserId eq discordUserId }.singleOrNull()?.get(SubjectTable.id)
    }

    /** Returns the subject of [discordUserId], created on first use. */
    fun idOf(tx: JdbcTransaction, discordUserId: Long): Long = tx.run {
        SubjectTable.insertIgnore { it[SubjectTable.discordUserId] = discordUserId }
        SubjectTable.selectAll().where { SubjectTable.discordUserId eq discordUserId }.single()[SubjectTable.id]
    }
}
