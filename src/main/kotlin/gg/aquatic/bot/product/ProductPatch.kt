package gg.aquatic.bot.product

/** The fields of an edit; only [ProductRules] builds one. A name or slug cannot be cleared, so they are plain nullables. */
@ConsistentCopyVisibility
data class ProductPatch internal constructor(
    val newSlug: String?,
    val name: String?,
    val discordRoleId: Change<Long>,
    val ticketCategoryId: Change<Long>,
    val versionSource: Change<String>,
    val supportedVersions: Change<String>,
    val bstatsPluginId: Change<Int> = Change.Keep,
    val githubRepo: Change<String> = Change.Keep,
    val pingRoleId: Change<Long> = Change.Keep,
)
