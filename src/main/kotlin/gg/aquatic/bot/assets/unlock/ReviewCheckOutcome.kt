package gg.aquatic.bot.assets.unlock

/** What a check that asked the marketplace found. [LOOKUP_UNAVAILABLE] covers a failed or rate-limited lookup and a grant refused after a review was found. */
enum class ReviewCheckOutcome { GRANTED, NOT_REVIEWED, LOOKUP_UNAVAILABLE }
