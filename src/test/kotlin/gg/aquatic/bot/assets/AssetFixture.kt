package gg.aquatic.bot.assets

import gg.aquatic.bot.assets.grant.AssetGrants
import gg.aquatic.bot.assets.unlock.ReviewCheckStore
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.persistence.PostgresTestDatabase
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductInput
import gg.aquatic.bot.product.ProductResult
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.Validation
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.assertIs

/** A migrated database with the asset services on it, shared by the asset integration tests. */
internal class AssetFixture {
    val database = PostgresTestDatabase.startedService()
    val audited = AuditedTransactions(database)
    val log = AuditLog(database)
    val licenses = LicenseStore(database)
    val grants = AssetGrants(database, audited)
    val checks = ReviewCheckStore(database)
    val store = AssetStore(database, audited, licenses, grants)
    val staff = Actor.Staff(111L)
    val reason = checkNotNull(Reason.parse("because tests"))

    suspend fun product(slug: String = "crates"): Long {
        val input = assertIs<Validation.Valid<ProductInput>>(ProductRules.input(slug, "Crates", null, 7L, "https://example.com/v", "1.21")).value
        return assertIs<ProductResult.Ok<Product>>(ProductService(audited).create(staff, reason, input)).value.id
    }

    suspend fun license(member: Long, productId: Long) {
        audited.write(staff, reason) { licenses.create(it, productId, member, LicenseSource.MANUAL) }
    }

    suspend fun asset(
        productId: Long,
        access: AssetAccess = AssetAccess.OPEN,
        marketplace: Marketplace? = null,
        withFile: Boolean = true,
    ): Asset {
        val created = store.create(staff, reason, AssetInput(productId, "Starter config", kind = AssetKind.CONFIG, access = access, unlockMarketplace = marketplace))
        return if (withFile) attach(created.id) else created
    }

    suspend fun attach(assetId: Long, key: String = "assets/$assetId/${java.util.UUID.randomUUID()}"): Asset {
        val upload = checkNotNull(store.beginUpload(assetId, key, "config.zip", 10, "a".repeat(64), "application/zip", later()))
        return assertIs<UploadCompletion.Completed>(store.completeUpload(staff, reason, upload.id)).asset
    }

    suspend fun history(assetId: Long) = log.history(AuditTarget(AuditTargetKind.ASSET, assetId))

    fun later(): Instant = Instant.now().plus(15, ChronoUnit.MINUTES)
}
