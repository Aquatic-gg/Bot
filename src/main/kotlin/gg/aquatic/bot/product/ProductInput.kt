package gg.aquatic.bot.product

/** A new product's fields; only [ProductRules] builds one, so every instance has passed validation. */
@ConsistentCopyVisibility
data class ProductInput internal constructor(
    val slug: String,
    val name: String,
    val discordRoleId: Long?,
    val ticketCategoryId: Long?,
    val versionSource: String?,
    val supportedVersions: String?,
    val bstatsPluginId: Int? = null,
    val githubRepo: String? = null,
    val pingRoleId: Long? = null,
)
