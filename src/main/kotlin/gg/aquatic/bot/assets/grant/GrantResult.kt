package gg.aquatic.bot.assets.grant

sealed interface GrantResult {
    data class Granted(val grant: AssetGrant) : GrantResult

    /** A live grant of the same scope exists; nothing changed and nothing was audited. */
    data object AlreadyGranted : GrantResult

    /** The named asset does not exist or belongs to another product. */
    data object AssetMismatch : GrantResult

    data object ProductMissing : GrantResult
}
