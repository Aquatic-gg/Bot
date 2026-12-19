package gg.aquatic.bot.api.staff

import gg.aquatic.bot.assets.AssetStore
import gg.aquatic.bot.assets.grant.AssetGrants
import gg.aquatic.bot.assets.storage.AssetStorage
import gg.aquatic.bot.assets.unlock.ReviewCheckStore

/** What the staff asset routes work on; [maxBytes] is the largest file a staff member may declare. */
class AssetAdminServices(
    val store: AssetStore,
    val grants: AssetGrants,
    val checks: ReviewCheckStore,
    val storage: AssetStorage,
    val maxBytes: Long,
)
