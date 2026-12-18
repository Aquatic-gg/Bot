package gg.aquatic.bot.release

/** `v1.2.0` and `1.2.0` are one release. Rows written before this are keyed with whichever spelling arrived, so lookups try all of them. */
internal object ReleaseTag {
    fun bare(tag: String): String = tag.removePrefix("v").removePrefix("V")

    fun spellings(tag: String): List<String> = bare(tag).let { listOf(it, "v$it", "V$it") }
}
