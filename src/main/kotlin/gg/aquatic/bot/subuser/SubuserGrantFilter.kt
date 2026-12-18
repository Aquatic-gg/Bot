package gg.aquatic.bot.subuser

/** Every field that is set narrows the list; [holderDiscordId] and [productId] are those of the license the grant is on. */
data class SubuserGrantFilter(
    val holderDiscordId: Long? = null,
    val granteeDiscordId: Long? = null,
    val productId: Long? = null,
)
