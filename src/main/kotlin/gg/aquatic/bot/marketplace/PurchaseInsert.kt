package gg.aquatic.bot.marketplace

/** The outcome of storing a purchase. */
sealed interface PurchaseInsert {
    data class Inserted(val record: PurchaseRecord) : PurchaseInsert

    /** The payment is already linked, to [byLicense]. */
    data class AlreadyClaimed(val byLicense: Long) : PurchaseInsert
}
