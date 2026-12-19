package gg.aquatic.bot.assets.unlock

import gg.aquatic.bot.product.Marketplace

/** The outcome of a member's review check; none of these carries provider text. */
sealed interface UnlockResult {
    /** The asset does not exist or the member may not see it. */
    data object NoAccess : UnlockResult

    /** The member can already download it. */
    data object AlreadyOpen : UnlockResult

    /** [marketplace] cannot be checked automatically, so staff unlock by hand. */
    data class ManualOnly(val marketplace: Marketplace) : UnlockResult

    /** The member has no BuiltByBit purchase of the product linked to their account. */
    data object NotLinked : UnlockResult

    data class Cooldown(val seconds: Long) : UnlockResult

    /** Too many checks overall right now. */
    data object Busy : UnlockResult

    /** The marketplace could not be asked or answered incompletely; nothing was granted. */
    data object Unavailable : UnlockResult

    /** The marketplace answered fully and holds no review by the member. */
    data object NotFound : UnlockResult

    data object Unlocked : UnlockResult
}
