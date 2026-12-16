package gg.aquatic.bot.analysis.source

/** Where a text to analyze comes from. */
sealed interface TextSource {
    /** What to call this source when a reply has to say it could not be read. */
    val label: String

    /** A file attached to a message; [size] is what Discord reports, never trusted for limits. */
    data class Attachment(val name: String, val size: Long, val url: String) : TextSource {
        override val label: String get() = name
        val isYaml: Boolean get() = TextFetcher.hasYamlExtension(name)
    }

    /** A log on mclo.gs, by its id. */
    data class Mclogs(val id: String) : TextSource {
        override val label: String get() = "mclo.gs/$id"
    }

    /** Text pasted into the message itself. */
    data class Pasted(val text: String) : TextSource {
        override val label: String get() = "the pasted text"
    }
}
