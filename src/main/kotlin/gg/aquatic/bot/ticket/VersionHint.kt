package gg.aquatic.bot.ticket

object VersionHint {
    private val release = Regex("""[vV]?(?:0|[1-9][0-9]{0,8})(?:\.(?:0|[1-9][0-9]{0,8})){1,3}""")

    fun text(reported: String, latest: String): String? {
        val installed = parts(reported) ?: return null
        val available = parts(latest) ?: return null
        if (installed.size != available.size) return null
        val change = installed.indices.firstOrNull { installed[it] != available[it] } ?: return null
        if (installed[change] > available[change]) return null
        return "Update the plugin to $latest and check whether the problem persists."
    }

    private fun parts(value: String): List<Int>? =
        value.takeIf(release::matches)?.trimStart('v', 'V')?.split('.')?.map(String::toInt)
}
