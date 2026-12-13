package gg.aquatic.bot.pings

/** One product members can opt in to: its [name] and the role that pings them. */
data class PingChoice(val roleId: Long, val name: String) {
    /** The option value shown to Discord; submitted values are matched against this, never trusted. */
    val value: String get() = roleId.toString()
}
