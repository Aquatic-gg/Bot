package gg.aquatic.bot.subuser

/** Why a grant ended. Only REMOVED, by the holder, counts against the swap quota. */
enum class SubuserEndKind { REMOVED, DECLINED, EXPIRED, LICENSE_ENDED }
