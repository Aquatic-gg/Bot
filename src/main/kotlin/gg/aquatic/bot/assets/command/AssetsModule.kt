package gg.aquatic.bot.assets.command

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.assets.AssetStore
import gg.aquatic.bot.assets.download.AssetDownloadService
import gg.aquatic.bot.assets.grant.AssetGrants
import gg.aquatic.bot.assets.storage.AssetStorage
import gg.aquatic.bot.assets.storage.S3AssetStorage
import gg.aquatic.bot.assets.storage.UnconfiguredAssetStorage
import gg.aquatic.bot.assets.unlock.AssetUnlockService
import gg.aquatic.bot.assets.unlock.BuiltByBitReviewLookup
import gg.aquatic.bot.assets.unlock.ReviewCheckStore
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.config.AssetConfig
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.marketplace.ListingRefs
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.stats.fetch.Fetcher
import java.time.Clock
import java.time.Duration

/**
 * `/assets`, built from its configuration so [gg.aquatic.bot.app.BotApplication] lists it once. Without a storage bucket the
 * catalog and the grants work and downloads answer unavailable; without a BuiltByBit token every locked asset is unlocked by
 * staff only. The marketplace is reached through the shared [fetcher], so api.builtbybit.com is still paced once.
 */
class AssetsModule(
    config: AssetConfig,
    database: Database,
    audited: AuditedTransactions,
    licenses: LicenseStore,
    products: suspend () -> List<Product>,
    fetcher: Fetcher,
    builtByBitToken: String?,
    authScheme: String,
    clock: Clock = Clock.systemUTC(),
) : Service {
    override val name: String = "assets"

    val grants = AssetGrants(database, audited)
    val store = AssetStore(database, audited, licenses, grants, clock)
    val storage: AssetStorage = config.storage?.let { S3AssetStorage(it, config.maxBytes) } ?: UnconfiguredAssetStorage

    val checks = ReviewCheckStore(database)

    private val unlock = AssetUnlockService(
        database,
        store,
        grants,
        checks,
        builtByBitToken?.let { BuiltByBitReviewLookup(BuiltByBitClient(fetcher, it, authScheme)) },
        ListingRefs(products),
        clock,
    )
    private val download = AssetDownloadService(database, store, storage, Duration.ofSeconds(config.linkTtlSeconds.toLong()), clock)

    val command = AssetsCommand(store, products, clock)
    val buttons = AssetButtons(unlock, download, clock)
    val select = AssetSelect(store, products, clock)

    override suspend fun start() = Unit

    override suspend fun stop() {
        (storage as? AutoCloseable)?.close()
    }
}
