package gg.aquatic.bot.analysis.log

/** Finds the Java stack traces in a log, at most [MAX_TRACES] with [MAX_FRAMES] frames per cause. */
object StackTraceExtractor {
    const val MAX_TRACES = 5
    const val MAX_FRAMES = 30
    private const val MAX_MESSAGE = 200

    private val header = Regex("""(?:\[[^\]]{0,60}\]:?\s*)?(Caused by:\s*)?((?:[\w$]+\.)+[\w$]*(?:Exception|Error))(?::\s?(.*))?""")
    private val frame = Regex("""\s*(?:\[[^\]]{0,60}\]:?\s*)?at\s+([\w$.<>/\-]{1,300})\(([^)]{0,200})\).*""")
    private val omitted = Regex("""\s*\.\.\. \d+ (?:more|common frames omitted)\s*""")
    private val suppressed = Regex("""\s*Suppressed:.*""")
    private val jdkPrefixes = listOf("java.", "javax.", "jdk.", "sun.", "com.sun.")

    private class Cause(val type: String, val message: String?) {
        val frames = ArrayList<String>()
    }

    fun extract(lines: List<String>): List<StackTrace> {
        val traces = ArrayList<StackTrace>()
        var causes = ArrayList<Cause>()
        var inSuppressed = false

        fun flush() {
            val root = causes.lastOrNull()
            if (root != null && root.frames.isNotEmpty()) {
                val first = causes.first()
                traces += StackTrace(
                    first.type, first.message, root.type, root.message, root.frames.toList(),
                    root.frames.firstOrNull { !isJdk(it) },
                )
            }
            causes = ArrayList()
            inSuppressed = false
        }

        for (line in lines) {
            val head = header.matchEntire(line)
            if (head != null) {
                if (head.groups[1] == null) flush()
                inSuppressed = false
                if (traces.size >= MAX_TRACES) return traces
                causes += Cause(head.groupValues[2], head.groups[3]?.value?.trim()?.take(MAX_MESSAGE)?.ifEmpty { null })
                continue
            }
            if (causes.isEmpty()) continue
            val at = frame.matchEntire(line)
            when {
                at != null -> {
                    val frames = causes.last().frames
                    if (!inSuppressed && frames.size < MAX_FRAMES) frames += "${at.groupValues[1].substringAfterLast('/')}(${at.groupValues[2]})"
                }
                suppressed.matches(line) -> inSuppressed = true
                omitted.matches(line) -> Unit
                else -> flush()
            }
        }
        flush()
        return traces.take(MAX_TRACES)
    }

    private fun isJdk(frame: String): Boolean = jdkPrefixes.any { frame.startsWith(it) }
}
