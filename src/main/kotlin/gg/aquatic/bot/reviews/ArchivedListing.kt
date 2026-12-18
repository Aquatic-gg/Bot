package gg.aquatic.bot.reviews

/**
 * What the archive knows about one listing after storing its complete answer: the reviewers who hold the verified-buyer badge
 * (marketplace ids, used live and never stored) and the review refs the feed must not show.
 */
data class ArchivedListing(val badged: Set<String>, val suppressed: Set<String>)
