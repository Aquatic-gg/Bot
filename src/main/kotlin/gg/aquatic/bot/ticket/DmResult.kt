package gg.aquatic.bot.ticket

enum class DmResult {
    Delivered,

    /** The user takes no direct messages from the bot (Discord error 50007). */
    Closed,

    /** The user no longer exists (Discord error 10013). */
    UnknownUser,
}
