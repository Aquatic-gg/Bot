package gg.aquatic.bot.stats.source

/**
 * Which marketplace page a product's numbers come from, derived from the staff-typed version source. Only [SourceRefs]
 * builds one, so every field has already passed its host's strict shape.
 */
sealed interface SourceRef {
    /** Stable text kept next to the stored numbers; a different key means the numbers belong to another source. */
    val key: String

    data class Spiget(val resourceId: Long) : SourceRef {
        override val key get() = "spiget:$resourceId"
    }

    data class BuiltByBit(val resourceId: Long) : SourceRef {
        override val key get() = "builtbybit:$resourceId"
    }

    data class Modrinth(val slug: String) : SourceRef {
        override val key get() = "modrinth:$slug"
    }

    data class GitHub(val owner: String, val repo: String) : SourceRef {
        override val key get() = "github:$owner/$repo"
    }
}
