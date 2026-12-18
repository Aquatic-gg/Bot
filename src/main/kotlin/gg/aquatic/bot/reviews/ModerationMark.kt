package gg.aquatic.bot.reviews

import java.time.Instant

/** Who last hid, restored or deleted a review; [userId] is null once the person's Discord id was erased. */
data class ModerationMark(val at: Instant, val userId: Long?, val reason: String)
