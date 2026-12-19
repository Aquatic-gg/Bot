package gg.aquatic.bot.staff

/** Reads guild members for the staff member search; it never caches, so a member who left or renamed is seen at once. */
interface MemberDirectory {
    /**
     * Members whose username, global name or nickname starts with [prefix] (case-insensitive), at most [limit].
     * Null when Discord cannot answer now, which is not the same as no match.
     */
    suspend fun search(prefix: String, limit: Int): List<DirectoryMember>?

    /** The members among [ids] still in the guild; a missing id left or could not be read, never an error. */
    suspend fun cards(ids: Set<Long>): Map<Long, DirectoryMember>
}
