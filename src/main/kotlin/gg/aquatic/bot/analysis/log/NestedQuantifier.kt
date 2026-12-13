package gg.aquatic.bot.analysis.log

/** Spots a group that holds an unbounded repeat and is itself repeated without bound, the shape behind catastrophic backtracking. */
internal object NestedQuantifier {
    private val OPEN_ENDED = Regex("\\{\\d+,}")

    fun isNested(pattern: String): Boolean {
        val groups = ArrayDeque<Boolean>()
        groups.addLast(false)
        var i = 0
        while (i < pattern.length) {
            when (pattern[i]) {
                '\\' -> i++
                '[' -> i = endOfClass(pattern, i)
                '(' -> groups.addLast(false)
                ')' -> if (groups.size > 1) {
                    val inner = groups.removeLast()
                    val repeated = repeatsWithoutBound(pattern, i + 1)
                    if (inner && repeated) return true
                    if (inner || repeated) markRepeat(groups)
                }
                '*', '+' -> markRepeat(groups)
                '{' -> if (OPEN_ENDED.matchesAt(pattern, i)) markRepeat(groups)
            }
            i++
        }
        return false
    }

    private fun markRepeat(groups: ArrayDeque<Boolean>) {
        groups.removeLast()
        groups.addLast(true)
    }

    private fun repeatsWithoutBound(pattern: String, at: Int): Boolean {
        val next = pattern.getOrNull(at) ?: return false
        return next == '*' || next == '+' || (next == '{' && OPEN_ENDED.matchesAt(pattern, at))
    }

    private fun endOfClass(pattern: String, start: Int): Int {
        var i = start + 1
        if (pattern.getOrNull(i) == '^') i++
        if (pattern.getOrNull(i) == ']') i++
        while (i < pattern.length && pattern[i] != ']') {
            if (pattern[i] == '\\') i++
            i++
        }
        return i
    }
}
