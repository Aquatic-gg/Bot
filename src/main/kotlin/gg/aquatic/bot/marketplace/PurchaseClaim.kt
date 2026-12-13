package gg.aquatic.bot.marketplace

/**
 * What a member gives `/verify` to prove a purchase. The command does not read it, each [MarketplaceProvider] validates its
 * own: BuiltByBit takes the buyer id as [proof]; SpigotMC takes the PayPal transaction id as [proof] and the Spigot name as [account].
 */
data class PurchaseClaim(val proof: String, val account: String? = null)
