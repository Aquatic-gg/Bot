package gg.aquatic.bot.product

/** Why a product write was refused; nothing was changed and nothing was audited. */
sealed interface ProductError {
    data class SlugTaken(val slug: String) : ProductError

    /** The product already has licenses, so its slug can no longer change. */
    data class SlugLocked(val slug: String) : ProductError

    data class RoleTaken(val discordRoleId: Long) : ProductError

    /** The role already is another product's ping role, or a product, subuser or retired role. */
    data class PingRoleTaken(val pingRoleId: Long) : ProductError

    /** The edit would make the product role and its ping role the same role. */
    data object SameRoles : ProductError

    data class GithubRepoTaken(val githubRepo: String) : ProductError

    data class NotFound(val slug: String) : ProductError

    data class AlreadyArchived(val slug: String) : ProductError

    data class ListingMissing(val slug: String, val marketplace: Marketplace) : ProductError

    /** The edit would leave every field as it is, so there is nothing to audit. */
    data object NothingToChange : ProductError
}
