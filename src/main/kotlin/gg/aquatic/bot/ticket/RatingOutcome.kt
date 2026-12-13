package gg.aquatic.bot.ticket

enum class RatingOutcome {
    Rated,
    AlreadyRated,

    /** Not the opener, not a closed ticket, or a value outside 1 to 5. */
    Refused,
}
