package gg.aquatic.bot.assets.grant

sealed interface RevokeResult {
    data class Revoked(val grant: AssetGrant) : RevokeResult

    data object AlreadyRevoked : RevokeResult

    data object Missing : RevokeResult
}
