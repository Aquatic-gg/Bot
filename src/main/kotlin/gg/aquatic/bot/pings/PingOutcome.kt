package gg.aquatic.bot.pings

/** What one submission of the menu did. Names are product names. */
sealed interface PingOutcome {
    /**
     * [ignored] is set when the submission named something that is not an offered, active ping role. [withheld] are the
     * roles that were not added because they carry a permission no ping role may have.
     */
    data class Changed(
        val added: List<String>,
        val removed: List<String>,
        val failed: List<String>,
        val ignored: Boolean,
        val withheld: List<String> = emptyList(),
    ) : PingOutcome

    data class Unchanged(val ignored: Boolean) : PingOutcome

    data class Cooldown(val seconds: Long) : PingOutcome

    data object NoPings : PingOutcome

    data object NotMember : PingOutcome

    data object Unavailable : PingOutcome
}
