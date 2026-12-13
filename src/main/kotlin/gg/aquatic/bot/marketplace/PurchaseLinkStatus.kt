package gg.aquatic.bot.marketplace

/** Where a stored purchase stands. [REFUNDED] is final: staff restore a refunded license by hand. */
enum class PurchaseLinkStatus { ACTIVE, EXPIRED, REFUNDED }
