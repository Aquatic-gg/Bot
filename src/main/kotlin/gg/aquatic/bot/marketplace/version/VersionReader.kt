package gg.aquatic.bot.marketplace.version

/** Reads the latest version of one marketplace resource. It never throws for a bad answer; that is a [VersionRead.Failed]. */
fun interface VersionReader {
    suspend fun latest(resourceId: String): VersionRead
}
