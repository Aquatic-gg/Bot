package gg.aquatic.bot.staff

/** Looks up the guild roles of a Discord user. Implementations must not block a thread. */
fun interface StaffDirectory {
    suspend fun roles(userId: Long): MemberRoles
}
