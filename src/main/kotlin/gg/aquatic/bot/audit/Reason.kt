package gg.aquatic.bot.audit

/** Why a change was made: staff-typed text, trimmed, 3 to 500 characters, newlines allowed, other control characters not. */
@JvmInline
value class Reason internal constructor(val text: String) {
    override fun toString(): String = text

    companion object {
        const val MIN_LENGTH = 3
        const val MAX_LENGTH = 500

        fun parse(raw: String): Reason? {
            val trimmed = raw.trim()
            val length = trimmed.codePointCount(0, trimmed.length)
            if (length < MIN_LENGTH || length > MAX_LENGTH) return null
            if (trimmed.any { it != '\n' && Character.isISOControl(it) }) return null
            return Reason(trimmed)
        }
    }
}
