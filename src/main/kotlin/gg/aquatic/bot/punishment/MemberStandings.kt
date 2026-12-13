package gg.aquatic.bot.punishment

/** Reads the [PunishStanding] of a staff member and a target from Discord, for callers that have no interaction to take it from. Never throws except for cancellation. */
fun interface MemberStandings {
    suspend fun of(actorId: Long, targetId: Long): StandingLookup
}
