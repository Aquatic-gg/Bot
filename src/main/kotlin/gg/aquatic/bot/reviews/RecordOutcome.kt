package gg.aquatic.bot.reviews

/** What one complete answer changed; [canary] is set when the answer listed none of two or more stored reviews, so nothing was delisted. */
data class RecordOutcome(val created: Int, val updated: Int, val delisted: Int, val canary: Boolean)
