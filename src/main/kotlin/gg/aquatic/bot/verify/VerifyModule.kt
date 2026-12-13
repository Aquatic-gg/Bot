package gg.aquatic.bot.verify

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.config.VerifyConfig
import gg.aquatic.bot.discord.DirectMessages
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.marketplace.MarketplaceModule
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.PurchaseLinks
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.verify.review.JdaReviewChannel
import gg.aquatic.bot.verify.review.ReviewService
import gg.aquatic.bot.verify.review.ReviewStore
import net.dv8tion.jda.api.entities.Guild
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * `/verify`, built from its configuration so [gg.aquatic.bot.app.BotApplication] lists it once. It only runs while the staff
 * review channel is fit: a channel the bot cannot post in, or one everybody can read, keeps it off, with the reason in the log.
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
    clock: Clock = Clock.systemUTC(),
) : Service {
    override val name: String = "verify"

    private val logger = LoggerFactory.getLogger(VerifyModule::class.java)

    @Volatile
    private var ready = false

    private val channel = JdaReviewChannel(config.reviewChannelId, guild)
    private val flags = ClaimFlags(audited, channel, clock)
    private val providers = marketplace?.providers ?: MarketplaceProviders(emptyList())
    private val reviews = ReviewService(
        audited, reviewStore, links, licenseService, licenses, punishments, channel, flags, directMessages,
        { id -> products().firstOrNull { it.id == id }?.name }, clock,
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
    )

    val command = VerifyCommand(providers, service, products, ::isReady)
    val buttons = VerifyButtons()
    val modals = VerifyModals(providers, service, reviews, ::isReady)

    private fun isReady() = ready

    override suspend fun start() {
        val problems = channel.problems()
        ready = problems.isEmpty()
        if (!ready) logger.error("Verification stays off: {}", problems.joinToString("; "))
    }

    override suspend fun stop() = Unit
}
