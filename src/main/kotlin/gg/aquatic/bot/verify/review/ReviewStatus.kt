package gg.aquatic.bot.verify.review

/** Where a manual verification review stands; only a PENDING review can still be decided. */
enum class ReviewStatus { PENDING, APPROVED, DENIED, DISCARDED, EXPIRED }
