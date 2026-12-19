package gg.aquatic.bot.lookup

import java.time.Instant

/** One member found by the staff search; [name] and [avatarUrl] are null when the member left the guild or Discord could not be read. */
data class MemberMatch(val id: Long, val name: String?, val avatarUrl: String?, val lastActivityAt: Instant?)
