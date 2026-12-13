package gg.aquatic.bot.release

/** Hand-written minimal GitHub `release` payloads. */
object ReleasePayloads {
    fun release(
        action: String = "published",
        repo: String = "Aquatic-GG/Crates",
        tag: String = "v1.2.0",
        name: String? = "Spring update",
        body: String? = "- faster opening\n- fixed a bug",
        draft: Boolean = false,
        prerelease: Boolean = false,
        url: String = "https://github.com/Aquatic-GG/Crates/releases/tag/v1.2.0",
    ): String {
        fun text(value: String?) = value?.let { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"" } ?: "null"
        return """{"action":"$action","release":{"tag_name":"$tag","name":${text(name)},"body":${text(body)},"html_url":"$url",""" +
            """"draft":$draft,"prerelease":$prerelease,"published_at":"2026-03-01T12:00:00Z"},"repository":{"full_name":"$repo"}}"""
    }
}
