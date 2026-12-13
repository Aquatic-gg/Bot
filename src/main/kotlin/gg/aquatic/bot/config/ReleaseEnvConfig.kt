package gg.aquatic.bot.config

object ReleaseEnvConfig {
    const val RELEASE_CHANNEL_ID = "RELEASE_CHANNEL_ID"
    const val GITHUB_WEBHOOK_SECRET = "GITHUB_WEBHOOK_SECRET"

    private const val MIN_SECRET_LENGTH = 32
    private const val MAX_SECRET_LENGTH = 256

    // Printable characters only, no whitespace: a pasted secret with a trailing newline would never match GitHub's.
    private val SECRET = Regex("[\\x21-\\x7E]{$MIN_SECRET_LENGTH,$MAX_SECRET_LENGTH}")

    /**
     * Returns null when neither variable is set (release announcements stay off); setting only one is a problem. The
     * channel must differ from the ticket and the showcase channel: the showcase deletes unreferenced messages of its
     * own in its channel, and people write in the ticket channel. A problem names the variable and never quotes the secret.
     */
    fun load(env: Map<String, String>, problems: MutableList<String>, ticketChannelId: Long?, showcaseChannelId: Long?): ReleaseConfig? {
        val rawChannel = env[RELEASE_CHANNEL_ID]?.trim().takeUnless { it.isNullOrEmpty() }
        val rawSecret = env[GITHUB_WEBHOOK_SECRET]?.trim().takeUnless { it.isNullOrEmpty() }
        if (rawChannel == null && rawSecret == null) return null
        if (rawChannel == null || rawSecret == null) {
            problems += "$RELEASE_CHANNEL_ID and $GITHUB_WEBHOOK_SECRET must be set together"
            return null
        }
        val before = problems.size
        val channel = rawChannel.toLongOrNull()?.takeIf { it > 0 }
        if (channel == null) problems += "$RELEASE_CHANNEL_ID must be a positive whole number"
        if (!SECRET.matches(rawSecret)) {
            problems += "$GITHUB_WEBHOOK_SECRET must be $MIN_SECRET_LENGTH to $MAX_SECRET_LENGTH printable characters without spaces"
        }
        if (channel != null && channel == ticketChannelId) problems += "$RELEASE_CHANNEL_ID must not be the ticket channel"
        if (channel != null && channel == showcaseChannelId) problems += "$RELEASE_CHANNEL_ID must not be the showcase channel"
        return if (channel != null && problems.size == before) ReleaseConfig(channel, rawSecret) else null
    }
}
