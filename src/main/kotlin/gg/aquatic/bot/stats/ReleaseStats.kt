package gg.aquatic.bot.stats

import java.time.Instant

/** The version of the newest release announced for a product and when; it can be ahead of what a marketplace reports. */
data class ReleaseStats(val version: String, val at: Instant)
