package gg.aquatic.bot.punishment

import gg.aquatic.bot.reconcile.AccessBlock

/**
 * [withholdsAccess] is the cascade rule: a suspension or blacklist blocks the user's license access, and the reconciler
 * withholds it from the subusers of the user's licenses too. The other types touch no roles and no subusers.
 */
enum class PunishmentType(val withholdsAccess: Boolean) {
    WARN(false),
    MUTE(false),
    TICKET_BAN(false),
    LICENSE_SUSPEND(true),
    BLACKLIST(true),
    ;

    /** The block this type puts on [userId], for [productId] or for every product when it is null; null for the types that touch no roles. */
    fun block(userId: Long, productId: Long?): AccessBlock? = if (withholdsAccess) AccessBlock(userId, productId) else null
}
