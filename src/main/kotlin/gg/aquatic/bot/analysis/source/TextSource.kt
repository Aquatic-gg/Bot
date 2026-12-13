package gg.aquatic.bot.analysis.source

/** Where a text to analyze comes from. */
sealed interface TextSource {
    /** A file attached to a message; [size] is what Discord reports, never trusted for limits. */
    data class Attachment(val name: String, val size: Long, val url: String) : TextSource

    /** A log on mclo.gs, by its id. */
    data class Mclogs(val id: String) : TextSource

    /** Text pasted into the message itself. */
    data class Pasted(val text: String) : TextSource
}
