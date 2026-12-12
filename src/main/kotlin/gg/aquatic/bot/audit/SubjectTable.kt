package gg.aquatic.bot.audit

import org.jetbrains.exposed.v1.core.Table

/** Pseudonym for a person: audit rows point here, so erasing the Discord id leaves the chain intact. */
internal object SubjectTable : Table("subjects") {
    val id = long("id").autoIncrement()
    val discordUserId = long("discord_user_id").uniqueIndex().nullable()

    override val primaryKey = PrimaryKey(id)
}
