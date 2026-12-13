package gg.aquatic.bot.persistence

import java.io.File

/** The migration files the build bundles, so a test's expectation grows with them instead of naming fixed versions. */
object BundledMigrations {
    fun count(): Int {
        val directory = checkNotNull(BundledMigrations::class.java.classLoader.getResource(Migrations.LOCATION)) { "no ${Migrations.LOCATION} on the classpath" }
        val files = checkNotNull(File(directory.toURI()).list()) { "${Migrations.LOCATION} is not a directory" }
        return files.count { Regex("""V\d+__.+\.sql""").matches(it) }
    }
}
