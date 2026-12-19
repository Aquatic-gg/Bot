package gg.aquatic.bot.assets

import gg.aquatic.bot.license.License
import java.time.Instant

/** An asset with everything [AssetPolicy] needs for one member, so a service decides exactly once per asset. */
data class AssetCandidate(
    val asset: Asset,
    val licenses: List<License>,
    val hasGrant: Boolean,
    val accessBlocked: Boolean,
) {
    fun decision(now: Instant): AssetPolicy.Decision = AssetPolicy.of(licenses, asset, hasGrant, accessBlocked, now)
}
