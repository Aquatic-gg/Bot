package gg.aquatic.bot.staff

/** Display names of guild members, read in one batch; an id that is not resolvable now is absent from the result. */
fun interface MemberNames {
    suspend fun names(ids: Set<Long>): Map<Long, String>

    object None : MemberNames {
        override suspend fun names(ids: Set<Long>): Map<Long, String> = emptyMap()
    }
}
