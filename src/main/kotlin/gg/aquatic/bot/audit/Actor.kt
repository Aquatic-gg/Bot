package gg.aquatic.bot.audit

/** Who made a change: a staff member, or a named part of the bot acting on its own. */
sealed interface Actor {
    data class Staff(val discordUserId: Long) : Actor

    data class System(val source: String) : Actor {
        init {
            require(SOURCE.matches(source)) { "Actor source must match ${SOURCE.pattern}: '$source'" }
        }

        private companion object {
            val SOURCE = Regex("[a-z][a-z0-9:-]{1,39}")
        }
    }
}
