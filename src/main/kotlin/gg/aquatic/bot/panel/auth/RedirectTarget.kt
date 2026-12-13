package gg.aquatic.bot.panel.auth

object RedirectTarget {
    const val DEFAULT = "/panel"
    private const val MAX_LENGTH = 200
    private val allowed = Regex("/panel(/[A-Za-z0-9._~-]+)*/?")

    /** [next] when it is a plain path below `/panel`, else `/panel`; never a host, query or dot segment. */
    fun sanitize(next: String?): String {
        if (next == null || next.length > MAX_LENGTH || !allowed.matches(next)) return DEFAULT
        if (next.split('/').any { it == "." || it == ".." }) return DEFAULT
        return next
    }
}
