package gg.aquatic.bot.product

/** Where a product is sold. A listing URL must point at [host] or one of its subdomains. */
enum class Marketplace(val host: String) {
    BUILTBYBIT("builtbybit.com"),
    SPIGOTMC("spigotmc.org"),
    POLYMART("polymart.org"),
}
