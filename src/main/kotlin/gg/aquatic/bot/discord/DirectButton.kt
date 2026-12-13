package gg.aquatic.bot.discord

/** A button under a private message. [customId] is routed by the `ButtonRegistry` and is at most 100 characters. */
data class DirectButton(val customId: String, val label: String, val danger: Boolean = false) {
    init {
        require(customId.length in 1..MAX_ID) { "A button id has 1 to $MAX_ID characters" }
    }

    private companion object {
        const val MAX_ID = 100
    }
}
