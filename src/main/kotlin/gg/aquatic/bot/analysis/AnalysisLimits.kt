package gg.aquatic.bot.analysis

/** The bounds every analysis stays inside, whatever the input. */
object AnalysisLimits {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val YAML_BYTES = 128 * 1024
    const val MAX_LINES = 50_000
    const val MAX_LINE = 2_000
    const val DEADLINE_MILLIS = 2_000L
    const val MAX_SOURCES = 3
}
