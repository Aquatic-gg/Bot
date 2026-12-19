package gg.aquatic.bot.staff

/** A guild member as the directory shows them; [name] and [avatarUrl] are null for a member who is not resolvable now. */
data class DirectoryMember(val id: Long, val name: String?, val avatarUrl: String?)
