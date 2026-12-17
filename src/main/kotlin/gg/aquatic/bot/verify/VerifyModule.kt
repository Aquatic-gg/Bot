package gg.aquatic.bot.verify

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.app.Service
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.config.BuiltByBitOAuth
import gg.aquatic.bot.config.VerifyConfig
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.discord.DirectMessages
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.marketplace.MarketplaceModule
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitOAuthClient
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.verify.review.CheckedReviewChannel
import gg.aquatic.bot.verify.review.JdaReviewChannel
import gg.aquatic.bot.verify.review.ReviewMaintenanceJob
import gg.aquatic.bot.verify.review.ReviewService
import gg.aquatic.bot.verify.review.ReviewStore
import net.dv8tion.jda.api.entities.Guild
import java.time.Clock

/**
 * `/verify`, built from its configuration so [gg.aquatic.bot.app.BotApplication] lists it once. It only runs while the staff
 * review channel is fit, asked again on every use: a channel the bot cannot post in, or one everybody can read, keeps it off
 * until it is fixed, and each change is logged.
 * Without [marketplace] only the manual route exists.
 */
class VerifyModule(
    config: VerifyConfig,
    guild: () -> Guild?,
    audited: AuditedTransactions,
    reviewStore: ReviewStore,
    links: PurchaseLinks,
    licenseService: LicenseService,
    licenses: LicenseStore,
    punishments: PunishmentStore,
    directMessages: DirectMessages,
    marketplace: MarketplaceModule?,
    products: suspend () -> List<Product>,
    operations: MemberOperations,
    clock: Clock = Clock.systemUTC(),
    oauth: BuiltByBitOAuth? = null,
    trustProxy: Boolean = false,
) : Service {
    override val name: String = "verify"

    private val channel = CheckedReviewChannel(JdaReviewChannel(config.reviewChannelId, guild))
    private val flags = ClaimFlags(audited, channel, clock, operations)
    private val providers = marketplace?.providers ?: MarketplaceProviders(emptyList())
    private val reviews = ReviewService(
        audited, reviewStore, links, licenseService, licenses, punishments, channel, flags, directMessages,
        { id -> products().firstOrNull { it.id == id }?.name }, clock, operations,
    )
    private val service = VerifyService(
        providers,
        { marketplace?.listingRefs(it).orEmpty() },
        marketplace?.linker,
        AttemptLimiter(clock),
        flags,
        { payment -> links.claimantOf(payment) ?: reviewStore.approvedClaimantOf(payment) },
        reviews,
        products,
        audited,
        clock,
        operations,
    )

    val maintenance = ReviewMaintenanceJob(config, audited, reviewStore, channel, directMessages, clock)
    private val client = oauth?.let { BuiltByBitOAuthClient(it) }
    val routes: HttpRoutes? = client?.let { api ->
        val guard = ApiRateGuard(clock, trustProxy, ApiRateGuard.WRITE_PER_CLIENT, ApiRateGuard.WRITE_TOTAL)
        ConnectRoutes(operations, clock, guard) { guildId, member, code ->
            service.connect(member) {
                val server = guild()
                if (server == null || server.idLong != guildId || !isReady()) {
                    return@connect ProviderResult.Failed("Discord verification unavailable")
                }
                val identity = api.identify(code, member)
                if (identity is ProviderResult.Ok) server.retrieveMemberById(member).useCache(false).await()
                identity
            }
        }
    }
    val command = VerifyCommand(providers, service, products, operations, ::isReady, connect = client?.let { api ->
        { server, member -> operations.connections.issue(server, member, clock.instant())?.let(api::authorize) }
    })
    val buttons = VerifyButtons(operations, clock)
    val modals = VerifyModals(providers, service, reviews, operations, ::isReady)

    private suspend fun isReady() = channel.problems().isEmpty()

    override suspend fun start() {
        channel.problems()
    }

    override suspend fun stop() {
        client?.close()
    }
}
