package gg.aquatic.bot.discord

import gg.aquatic.bot.staff.DirectoryMember
import gg.aquatic.bot.staff.MemberDirectory
import net.dv8tion.jda.api.entities.Guild

/** The guild directory over the gateway (Request Guild Members). No guild yet (before login, after stop) reads as Discord being unavailable. */
class JdaMemberDirectory(private val guild: () -> Guild?) : MemberDirectory {
    override suspend fun search(prefix: String, limit: Int): List<DirectoryMember>? {
        val guild = guild() ?: return null
        return GuildMemberRoles.search(guild, prefix, limit)
    }

    override suspend fun cards(ids: Set<Long>): Map<Long, DirectoryMember> {
        if (ids.isEmpty()) return emptyMap()
        val guild = guild() ?: return emptyMap()
        return GuildMemberRoles.cards(guild, ids)
    }
}
