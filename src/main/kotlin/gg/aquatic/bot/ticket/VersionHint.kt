package gg.aquatic.bot.ticket

/** The line posted in a ticket thread comparing the version the opener reported with the latest one. */
object VersionHint {
    fun text(reported: String, latest: String): String =
        if (normalised(reported) == normalised(latest)) "You run $reported, the latest version." else "You run $reported, the latest is $latest."

    private fun normalised(version: String): String = version.removePrefix("v").removePrefix("V").lowercase()
}
