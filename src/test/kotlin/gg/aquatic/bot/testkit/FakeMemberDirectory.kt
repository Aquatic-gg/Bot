package gg.aquatic.bot.testkit

import gg.aquatic.bot.staff.DirectoryMember
import gg.aquatic.bot.staff.MemberDirectory

/** A guild directory that knows a fixed list of members and can be switched off like a Discord outage. */
class FakeMemberDirectory(var members: List<DirectoryMember> = emptyList(), var down: Boolean = false) : MemberDirectory {
    val prefixes = mutableListOf<String>()

    override suspend fun search(prefix: String, limit: Int): List<DirectoryMember>? {
        prefixes += prefix
        if (down) return null
        return members.filter { it.name?.startsWith(prefix, ignoreCase = true) == true }.take(limit)
    }

    override suspend fun cards(ids: Set<Long>): Map<Long, DirectoryMember> =
        if (down) emptyMap() else members.filter { it.id in ids }.associateBy { it.id }
}
