package gg.aquatic.bot.marketplace

/** Why a marketplace ended a purchase: [REFUNDED] and [DISPUTED] revoke and blacklist, [EXPIRED] is a temporary license that ran out. */
enum class EndedKind { REFUNDED, DISPUTED, EXPIRED }
