package gg.aquatic.bot.marketplace

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.marketplace.voxel.VoxelClient
import gg.aquatic.bot.marketplace.voxel.VoxelProvider
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.config.MarketplaceConfig
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitProvider
import gg.aquatic.bot.marketplace.link.OtherClaims
import gg.aquatic.bot.marketplace.link.PurchaseLinker
import gg.aquatic.bot.marketplace.poll.PurchasePollJob
import gg.aquatic.bot.marketplace.poll.PurchasePoller
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.punishment.ChargebackHook
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.stats.fetch.Fetcher
import java.time.Clock
import kotlin.time.Duration.Companion.minutes

/**
 * Purchase verification built from its configuration so [gg.aquatic.bot.app.BotApplication] lists it once: the providers,
 * the stored purchases, the linker a member's claim goes through, and the job that keeps linked licenses in step with the
 * marketplace. Only built when a marketplace token is configured.
 */
class MarketplaceModule(
    config: MarketplaceConfig,
    token: String?,
    fetcher: Fetcher,
    database: Database,
    audited: AuditedTransactions,
    licenses: LicenseStore,
    sync: LicenseSync,
    punishments: PunishmentStore,
    products: suspend () -> List<Product>,
    clock: Clock = Clock.systemUTC(),
    otherClaims: OtherClaims = OtherClaims.None,
) : Service {
    override val name = "marketplace"
    private val listings = ListingRefs(products)
    private val voxel = config.voxelApiKey?.let { VoxelClient(it) }

    override suspend fun start() = Unit

    override suspend fun stop() {
        voxel?.close()
    }

    val providers = MarketplaceProviders(listOfNotNull(
        token?.let { BuiltByBitProvider(BuiltByBitClient(fetcher, it, config.authScheme), clock) },
        voxel?.let(::VoxelProvider),
    ))
    val links = PurchaseLinks(database)
    val linker = PurchaseLinker(audited, VerificationGuard(punishments), licenses, sync, links, clock, otherClaims)

    val pollJobs = providers.marketplaces.map { market ->
        PurchasePollJob(
            PurchasePoller(
                checkNotNull(providers[market]),
                database,
                audited,
                links,
                licenses,
                sync,
                ChargebackHook(punishments),
            ),
            config.pollMinutes.minutes,
            clock,
        )
    }

    /** The listings of [marketplace] the provider can look purchases up for; BOT-16 passes them to [MarketplaceProvider.lookup]. */
    suspend fun listingRefs(marketplace: Marketplace): List<ListingRef> = listings.of(marketplace)
}
