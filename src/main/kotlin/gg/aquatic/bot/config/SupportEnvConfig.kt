package gg.aquatic.bot.config

internal object SupportEnvConfig {
    fun load(env: Map<String, String>, problems: MutableList<String>): Set<Long> {
        val raw = env["HELP_FORUM_IDS"]?.takeUnless { it.isBlank() } ?: return emptySet()
        val entries = raw.split(',', limit = 21)
        val ids = entries.mapNotNull { it.trim().toLongOrNull()?.takeIf { id -> id > 0 } }.toSet()
        if (ids.size != entries.size || ids.size > 20) {
            problems += "HELP_FORUM_IDS must list up to 20 distinct positive forum IDs separated by commas"
            return emptySet()
        }
        return ids
    }
}
