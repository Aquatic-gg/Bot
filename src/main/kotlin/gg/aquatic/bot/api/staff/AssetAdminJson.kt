package gg.aquatic.bot.api.staff

import gg.aquatic.bot.assets.AssetUpload
import gg.aquatic.bot.assets.StaffAsset
import gg.aquatic.bot.assets.grant.AssetGrant
import gg.aquatic.bot.assets.storage.UploadTarget
import gg.aquatic.bot.assets.unlock.ReviewCheck
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The wire shapes of the staff asset routes: never an object key, a download link or a marketplace buyer reference. */
internal object AssetAdminJson {
    fun asset(staff: StaffAsset, product: String): JsonObject {
        val asset = staff.asset
        return JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive(asset.id.toString()),
                "product" to JsonPrimitive(product),
                "title" to JsonPrimitive(asset.title),
                "description" to JsonPrimitive(asset.description),
                "version" to JsonPrimitive(asset.version),
                "kind" to JsonPrimitive(asset.kind.name),
                "access" to JsonPrimitive(asset.access.name),
                "unlockMarketplace" to (asset.unlockMarketplace?.let { JsonPrimitive(it.name) } ?: JsonNull),
                "file" to (
                    asset.file?.let {
                        JsonObject(
                            linkedMapOf(
                                "name" to JsonPrimitive(it.name),
                                "size" to JsonPrimitive(it.sizeBytes),
                                "sha256" to JsonPrimitive(it.sha256),
                            ),
                        )
                    } ?: JsonNull
                    ),
                "downloadCount" to JsonPrimitive(asset.downloadCount),
                "activeGrants" to JsonPrimitive(staff.activeGrants),
                "archived" to JsonPrimitive(asset.archived),
                "createdAt" to JsonPrimitive(asset.createdAt.toString()),
                "updatedAt" to JsonPrimitive(asset.updatedAt.toString()),
            ),
        )
    }

    fun assetPage(assets: List<StaffAsset>, products: Map<Long, String>, next: Long?): JsonObject = JsonObject(
        linkedMapOf(
            "assets" to JsonArray(assets.map { asset(it, checkNotNull(products[it.asset.productId]) { "Product ${it.asset.productId} is missing" }) }),
            "nextCursor" to (next?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
        ),
    )

    fun grant(grant: AssetGrant, product: String, check: ReviewCheck?): JsonObject = JsonObject(
        linkedMapOf(
            "id" to JsonPrimitive(grant.id.toString()),
            "userId" to JsonPrimitive(grant.memberDiscordId.toString()),
            "product" to JsonPrimitive(product),
            "asset" to (grant.assetId?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
            "source" to JsonPrimitive(grant.source.name),
            "grantedAt" to JsonPrimitive(grant.grantedAt.toString()),
            "reason" to (grant.reason?.let { JsonPrimitive(it) } ?: JsonNull),
            "revoked" to JsonPrimitive(grant.revoked),
            "lastReviewCheck" to (
                check?.let {
                    JsonObject(
                        linkedMapOf(
                            "marketplace" to JsonPrimitive(it.marketplace.name),
                            "outcome" to JsonPrimitive(it.outcome.name),
                            "checkedAt" to JsonPrimitive(it.checkedAt.toString()),
                        ),
                    )
                } ?: JsonNull
                ),
        ),
    )

    fun grantPage(grants: List<AssetGrant>, products: Map<Long, String>, checks: Map<Long, ReviewCheck>, next: Long?): JsonObject = JsonObject(
        linkedMapOf(
            "grants" to JsonArray(grants.map { grant(it, checkNotNull(products[it.productId]) { "Product ${it.productId} is missing" }, checks[it.id]) }),
            "nextCursor" to (next?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
        ),
    )

    fun reviewCheck(check: ReviewCheck, product: String): JsonObject = JsonObject(
        linkedMapOf(
            "userId" to JsonPrimitive(check.memberDiscordId.toString()),
            "product" to JsonPrimitive(product),
            "marketplace" to JsonPrimitive(check.marketplace.name),
            "outcome" to JsonPrimitive(check.outcome.name),
            "checkedAt" to JsonPrimitive(check.checkedAt.toString()),
        ),
    )

    fun reviewCheckPage(checks: List<ReviewCheck>, products: Map<Long, String>, next: Long?): JsonObject = JsonObject(
        linkedMapOf(
            "checks" to JsonArray(checks.map { reviewCheck(it, checkNotNull(products[it.productId]) { "Product ${it.productId} is missing" }) }),
            "nextCursor" to (next?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
        ),
    )

    fun upload(upload: AssetUpload, target: UploadTarget): JsonObject = JsonObject(
        linkedMapOf(
            "uploadId" to JsonPrimitive(upload.id.toString()),
            "url" to JsonPrimitive(target.url.toString()),
            "headers" to JsonObject(target.headers.mapValues { JsonPrimitive(it.value) }),
            "expiresAt" to JsonPrimitive(target.expiresAt.toString()),
        ),
    )
}
