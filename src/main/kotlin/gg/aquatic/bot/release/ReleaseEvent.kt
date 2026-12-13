package gg.aquatic.bot.release

import java.time.Instant

/** The parts of a GitHub `release` webhook the bot uses, already checked for shape; text is still untrusted. */
data class ReleaseEvent(
    val action: String,
    val repository: String,
    val tag: String,
    val name: String?,
    val body: String,
    val url: String?,
    val publishedAt: Instant?,
    val draft: Boolean,
    val prerelease: Boolean,
)
