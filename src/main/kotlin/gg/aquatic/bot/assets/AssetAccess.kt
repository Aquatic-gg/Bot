package gg.aquatic.bot.assets

/** Who may download an asset; the name is what assets.access stores. */
enum class AssetAccess {
    /** Any member who can see the product's assets. */
    OPEN,

    /** Only a member holding an unlock grant, which names the marketplace the review is left on. */
    REVIEW_LOCKED,
}
