package gg.aquatic.bot.verify

import gg.aquatic.bot.product.Marketplace

/** Custom ids of the verification components: `verify:<verb>:<argument>`. */
object VerifyCustomId {
    const val PREFIX = "verify"
    const val CLAIM = "claim"
    const val APPROVE = "approve"
    const val DENY = "deny"

    private const val MAX_ID_DIGITS = 18

    /** A parsed id; every value is checked, because a custom id is client input once it comes back in an event. */
    sealed interface Action {
        data class Voxel(val nonce: String) : Action

        data class Claim(val marketplace: Marketplace) : Action

        data class Approve(val reviewId: Long) : Action

        data class Deny(val reviewId: Long) : Action
    }

    fun voxel(nonce: String) = "$PREFIX:voxel:$nonce"

    fun claim(marketplace: Marketplace): String = "$PREFIX:$CLAIM:${marketplace.name}"

    fun approve(reviewId: Long): String = "$PREFIX:$APPROVE:$reviewId"

    fun deny(reviewId: Long): String = "$PREFIX:$DENY:$reviewId"

    /** The action of a verification id, or null for a malformed one: a wrong part count, an unknown verb or marketplace, a non-numeric or oversized number. */
    fun parse(customId: String): Action? {
        val parts = customId.split(':')
        if (parts.size != 3 || parts[0] != PREFIX) return null
        return when (parts[1]) {
            "voxel" -> parts[2].takeIf { it.matches(Regex("[a-f0-9]{32}")) }?.let(Action::Voxel)
            CLAIM -> Marketplace.entries.firstOrNull { it.name == parts[2] }?.let(Action::Claim)
            APPROVE -> number(parts[2])?.let(Action::Approve)
            DENY -> number(parts[2])?.let(Action::Deny)
            else -> null
        }
    }

    private fun number(text: String): Long? {
        if (text.isEmpty() || text.length > MAX_ID_DIGITS || !text.all { it in '0'..'9' }) return null
        return text.toLong().takeIf { it > 0 }
    }
}
