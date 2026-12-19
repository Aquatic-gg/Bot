package gg.aquatic.bot.assets.storage

object FileNames {
    const val MAX_LENGTH = 128

    /** At most [MAX_LENGTH] characters of `[A-Za-z0-9._ -]`; null when nothing usable is left. */
    fun sanitize(raw: String): String? {
        val kept = raw.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '_' || it == ' ' || it == '-' }
            .take(MAX_LENGTH)
            .trim()
        return kept.takeIf { it.isNotEmpty() && it.any { c -> c != '.' } }
    }
}
