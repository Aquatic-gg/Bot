package gg.aquatic.bot.product

/** Where a product is sold. A listing URL must point at [host] or one of its subdomains; [displayName] is how members and staff see it. */
enum class Marketplace(val host: String, val displayName: String) {
    BUILTBYBIT("builtbybit.com", "BuiltByBit"),
    SPIGOTMC("spigotmc.org", "SpigotMC"),
    POLYMART("polymart.org", "Polymart"),
}
