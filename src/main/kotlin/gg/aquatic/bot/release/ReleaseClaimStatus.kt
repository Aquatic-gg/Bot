package gg.aquatic.bot.release

enum class ReleaseClaimStatus {
    PENDING,
    POSTED,

    /** The product was archived or lost its ping setup before the post; nothing will be posted. */
    DROPPED,
}
