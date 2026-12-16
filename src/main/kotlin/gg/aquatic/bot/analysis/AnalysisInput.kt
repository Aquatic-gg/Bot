package gg.aquatic.bot.analysis

/** A text cut down to [AnalysisLimits]; [truncated] is true when bytes or lines were dropped. */
class AnalysisInput(val name: String, val lines: List<String>, val truncated: Boolean, clippedLine: Boolean = false) {
    /** Log matching can use shortened lines. YAML validation must reject even one clipped scalar. */
    val incomplete = truncated || clippedLine

    companion object {
        private const val BINARY_NUL_RATIO = 0.01

        /** Reads [bytes] as UTF-8 within the limits; null when the content is binary rather than text. */
        fun of(name: String, bytes: ByteArray): AnalysisInput? {
            val size = minOf(bytes.size, AnalysisLimits.MAX_BYTES)
            var nul = 0
            for (i in 0 until size) if (bytes[i].toInt() == 0) nul++
            if (nul > size * BINARY_NUL_RATIO) return null
            val text = String(bytes, 0, size, Charsets.UTF_8)
            val lines = ArrayList<String>()
            var truncated = bytes.size > size
            var clippedLine = false
            for (line in text.lineSequence()) {
                if (lines.size == AnalysisLimits.MAX_LINES) {
                    truncated = true
                    break
                }
                if (line.length > AnalysisLimits.MAX_LINE) clippedLine = true
                lines.add(line.take(AnalysisLimits.MAX_LINE))
            }
            return AnalysisInput(name, lines, truncated, clippedLine)
        }
    }
}
