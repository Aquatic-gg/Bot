package gg.aquatic.bot.app

import gg.aquatic.bot.analysis.AnalysisModule
import gg.aquatic.bot.paste.PasteModule
import gg.aquatic.bot.selfservice.SelfService
import gg.aquatic.bot.support.HelpForums
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.OpenApiRoutes
import gg.aquatic.bot.api.hook.KtorHookTransport
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.staff.AssetAdminServices
import gg.aquatic.bot.api.hook.RebuildHook
import gg.aquatic.bot.api.read.CatalogCache
import gg.aquatic.bot.api.read.PublicProductRoutes
import gg.aquatic.bot.api.read.PublicReviewRoutes
import gg.aquatic.bot.assets.AssetMaintenanceJob
import gg.aquatic.bot.assets.command.AssetsModule
import gg.aquatic.bot.audit.AuditCommand
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.AuditRetentionJob
import gg.aquatic.bot.config.BotConfig
import gg.aquatic.bot.command.CommandRegistry
import gg.aquatic.bot.command.HealthCommand
import gg.aquatic.bot.discord.DiscordService
import gg.aquatic.bot.faq.FaqCatalog
import gg.aquatic.bot.faq.FaqCommand
import gg.aquatic.bot.health.HealthCheck
import gg.aquatic.bot.health.HealthProbe
import gg.aquatic.bot.http.HealthRoutes
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.http.HttpServer
import gg.aquatic.bot.discord.JdaDirectMessages
import gg.aquatic.bot.discord.JdaMemberDirectory
import gg.aquatic.bot.discord.JdaMemberModeration
import gg.aquatic.bot.discord.JdaMemberStandings
import gg.aquatic.bot.expiry.ExpiryJob
import gg.aquatic.bot.expiry.LicenseExpirySweep
import gg.aquatic.bot.license.AccessPolicyStore
import gg.aquatic.bot.license.LicenseCascade
import gg.aquatic.bot.license.LicenseCommand
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseStore
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.lookup.LookupCommand
import gg.aquatic.bot.lookup.MemberSearch
import gg.aquatic.bot.lookup.StaffLists
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.marketplace.MarketplaceModule
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitClient
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitReviewProvider
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitUpdateClient
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.marketplace.version.MarketplaceVersionStore
import gg.aquatic.bot.marketplace.version.MarketplaceVersionViews
import gg.aquatic.bot.verify.VerifyModule
import gg.aquatic.bot.verify.review.ReviewOtherClaims
import gg.aquatic.bot.verify.review.ReviewStore
import gg.aquatic.bot.staff.audit.DatabaseStaffAuditTrail
import gg.aquatic.bot.staff.audit.LoggingStaffAuditTrail
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.pings.PingButton
import gg.aquatic.bot.pings.PingRoles
import gg.aquatic.bot.pings.PingSelect
import gg.aquatic.bot.pings.ReleasesCommand
import gg.aquatic.bot.privacy.ErasureRetentionJob
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.privacy.ForgetConfirmCommand
import gg.aquatic.bot.privacy.ForgetMeCommand
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductChangeListener
import gg.aquatic.bot.product.ProductCommand
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.product.RoleGuard
import gg.aquatic.bot.punishment.PardonCommand
import gg.aquatic.bot.punishment.PunishCommand
import gg.aquatic.bot.punishment.PunishmentService
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.PunishmentSweep
import gg.aquatic.bot.reconcile.JdaGuildRoleGateway
import gg.aquatic.bot.reconcile.RoleChangeLimiter
import gg.aquatic.bot.reconcile.RoleReconcileJob
import gg.aquatic.bot.reconcile.RoleReconciler
import gg.aquatic.bot.release.DatabaseReleaseClaims
import gg.aquatic.bot.release.JdaReleaseChannel
import gg.aquatic.bot.release.ReleaseAnnouncer
import gg.aquatic.bot.release.ReleaseChangelog
import gg.aquatic.bot.release.ReleaseRetryJob
import gg.aquatic.bot.release.ReleaseWebhookRoutes
import gg.aquatic.bot.reviewfeed.BuyerBadges
import gg.aquatic.bot.reviewfeed.FeedWriter
import gg.aquatic.bot.reviewfeed.ReviewFeedJob
import gg.aquatic.bot.reviewfeed.ReviewFeedPlanner
import gg.aquatic.bot.reviewfeed.ReviewFeedService
import gg.aquatic.bot.reviewfeed.ReviewFeedStartup
import gg.aquatic.bot.reviewfeed.channel.JdaReviewFeedChannel
import gg.aquatic.bot.reviewfeed.store.DatabaseReviewFeedStore
import gg.aquatic.bot.reviews.ReviewArchive
import gg.aquatic.bot.reviews.importing.ReviewImporter
import gg.aquatic.bot.reviews.moderation.ReviewModeration
import gg.aquatic.bot.reviews.moderation.ReviewSearch
import gg.aquatic.bot.reviews.store.DatabaseReviewStore
import gg.aquatic.bot.showcase.DatabaseShowcaseMessageStore
import gg.aquatic.bot.showcase.JdaShowcaseChannel
import gg.aquatic.bot.showcase.ShowcaseJob
import gg.aquatic.bot.showcase.ShowcaseRenderer
import gg.aquatic.bot.showcase.ShowcaseService
import gg.aquatic.bot.stats.StatsModule
import gg.aquatic.bot.subuser.SubuserButtons
import gg.aquatic.bot.subuser.SubuserCommand
import gg.aquatic.bot.subuser.SubuserGrantStore
import gg.aquatic.bot.subuser.SubuserService
import gg.aquatic.bot.schedule.JobScheduler
import gg.aquatic.bot.schedule.ScheduledJob
import gg.aquatic.bot.ticket.TicketButtons
import gg.aquatic.bot.ticket.TicketModals
import gg.aquatic.bot.ticket.TicketModule
import gg.aquatic.bot.ticket.TicketQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.minutes

/**
 * Composition root: the ordered service list below is the only place that knows every part.
 * Later features append their services, commands, routes and jobs here.
 */
class BotApplication(private val config: BotConfig) {
    private val logger = LoggerFactory.getLogger(BotApplication::class.java)

    private val database = Database(config)

    // The health check and /health reach the Discord service through lambdas: it is built after them, from the registry they feed.
    private val healthCheck: HealthCheck = HealthCheck(mapOf("database" to database.probe, "gateway" to HealthProbe { discord.probe.check() }))

    // Refused and staff API calls go to the audit log; the trail is a service so that it finishes its writes on stop.
    private val staffAuditTrail: DatabaseStaffAuditTrail? =
        if (config.api.serviceKeys != null) {
            DatabaseStaffAuditTrail(AuditedTransactions(database), LoggingStaffAuditTrail())
        } else {
            null
        }

    private val clock: Clock = Clock.systemUTC()

    private val marketplaceVersions = MarketplaceVersionStore(database)
    private val productCatalog = ProductCatalog(
        database,
        MarketplaceVersionViews(marketplaceVersions, MarketplaceVersionViews.staleAfter(config.marketplace.pollMinutes)),
    )
    private val catalogCache = CatalogCache(Clock.systemUTC()) { productCatalog.publicProducts() }
    private val rebuildHook = config.api.rebuildHook?.let { RebuildHook(it, KtorHookTransport(), Clock.systemUTC()) }

    private val subuserGrants = SubuserGrantStore(clock)

    private val directMessages = JdaDirectMessages({ discord.guild()?.jda })

    // A policy's subuser-role change is passed on to the reconciler, which is built later: it is reached through a lambda.
    private val accessPolicies = AccessPolicyStore { productId, oldRole -> roleReconciler.roleChanged(productId, oldRole) }

    // The store is the reconciler's access blocks and reconciles through it: the trigger reaches the reconciler through a lambda.
    private val punishments: PunishmentStore = PunishmentStore(
        database,
        AuditedTransactions(database),
        PunishmentCascade({ roleReconciler.enqueue(it) }, directMessages, LicenseInactiveListener.None),
        subuserGrants,
        LicenseStore(database),
        accessPolicies,
        clock,
    )

    /** The bundled FAQ entries; the entry point for features that answer from them. */
    val faq: FaqCatalog = FaqCatalog.fromClasspath()

    // The reconciler is the ReconcileTrigger for every license writer built later: `LicenseStore(database, roleReconciler)`.
    // It is also told when a product's role changes. The gateway reaches Discord through a lambda: the service is built after it.
    private val roleReconciler: RoleReconciler = RoleReconciler(
        database,
        LicenseStore(database),
        JdaGuildRoleGateway { discord.guild() },
        config.customerRoleId,
        grants = subuserGrants,
        blocks = punishments,
        policies = accessPolicies,
        now = clock::instant,
    )

    private val erasure = ErasureService(database, clock, clearPending = { paste.erase(it) }, reconcile = roleReconciler)

    private val memberModeration = JdaMemberModeration { discord.guild() }
    private val punishmentService = PunishmentService(punishments, memberModeration)

    private val licenseCascade = LicenseCascade(subuserGrants, accessPolicies, directMessages, roleReconciler, LicenseInactiveListener.None, clock)

    private val licenseService = LicenseService(
        AuditedTransactions(database),
        LicenseStore(database, roleReconciler),
        accessPolicies,
        licenseCascade,
        clock,
    )

    private val subuserService = SubuserService(
        database,
        AuditedTransactions(database),
        LicenseStore(database, roleReconciler),
        accessPolicies,
        subuserGrants,
        punishments,
        directMessages,
        directMessages,
        roleReconciler,
        clock,
    )

    // The stored numbers of every product: the refresher fills them, the ticket hint reads them.
    private val stats = StatsModule(
        config.stats,
        database,
        productCatalog,
        BotApplication::class.java.`package`?.implementationVersion ?: "dev",
        BuiltByBitClient.Companion::retryAfterOf,
        clock,
    )


    // A payment an approved manual review holds is claimed for the marketplace link too, so the review store is built first.
    private val reviewStore = ReviewStore(database)

    val marketplace: MarketplaceModule? = if (config.stats.builtByBitToken == null && config.marketplace.voxelApiKey == null) null else run {
        val licenses = LicenseStore(database, roleReconciler)
        MarketplaceModule(
            config.marketplace,
            config.stats.builtByBitToken,
            stats.fetcher,
            database,
            AuditedTransactions(database),
            licenses,
            LicenseSync(licenses, licenseCascade),
            punishments,
            { productCatalog.adminList() },
            clock,
            otherClaims = ReviewOtherClaims(reviewStore),
            versionRecords = marketplaceVersions,
            onVersionsChanged = catalogCache::invalidate,
        )
    }

    // Without a configured provider only /verify manual exists.
    private val verify: VerifyModule? = config.verify?.let {
        VerifyModule(
            it,
            { discord.guild() },
            AuditedTransactions(database),
            reviewStore,
            PurchaseLinks(database),
            licenseService,
            LicenseStore(database, roleReconciler),
            punishments,
            directMessages,
            marketplace,
            { productCatalog.adminList() },
            erasure.operations,
            clock,
            config.marketplace.oauth,
            config.api.trustProxy,
        )
    }

    // Always on: without a storage bucket downloads answer unavailable, without a BuiltByBit token locked assets are unlocked by staff.
    private val assets = AssetsModule(
        config.assets,
        database,
        AuditedTransactions(database),
        LicenseStore(database, roleReconciler),
        { productCatalog.adminList() },
        stats.fetcher,
        config.stats.builtByBitToken,
        config.marketplace.authScheme,
        clock,
    )

    // Off unless SHOWCASE_CHANNEL_ID is set. The channel reaches Discord through a lambda: the service is built after it.
    private val showcase: ShowcaseService? = config.showcase?.let {
        ShowcaseService(
            { productCatalog.adminList() },
            stats.store,
            DatabaseShowcaseMessageStore(database),
            JdaShowcaseChannel(it.channelId) { discord.guild() },
            ShowcaseRenderer(),
            clock,
        )
    }

    // Off unless the release environment group is set. A posted release is recorded for the displayed version, then the showcase card is refreshed.
    private val releaseClaims = DatabaseReleaseClaims(database)
    private val releaseAnnouncer: ReleaseAnnouncer? = config.release?.let {
        ReleaseAnnouncer(
            releaseClaims,
            JdaReleaseChannel(it.channelId) { discord.guild() },
            { productCatalog.adminList() },
            stats.refresher::recordRelease,
            { productId -> showcase?.refresh(productId) },
            ReleaseChangelog(
                config.stats.builtByBitToken?.let { BuiltByBitUpdateClient(stats.fetcher, it, config.marketplace.authScheme) },
            ),
            clock,
        )
    }

    // Collects reviews into the review store whenever BUILTBYBIT_API_TOKEN is set; mirrors them into Discord only with REVIEW_FEED_CHANNEL_ID too. Its own stateless client shares the stats fetcher, so api.builtbybit.com is still paced once.
    private val storedReviews = DatabaseReviewStore(database)
    private val reviewFeedStartup = ReviewFeedStartup.decide(config.reviewFeed?.channelId, config.stats.builtByBitToken != null)
    private val reviewFeed: ReviewFeedService? = config.stats.builtByBitToken?.takeUnless { reviewFeedStartup is ReviewFeedStartup.Off }?.let { token ->
        val feed = (reviewFeedStartup as? ReviewFeedStartup.On)?.let { on ->
            val store = DatabaseReviewFeedStore(database)
            val channel = JdaReviewFeedChannel(on.channelId) { discord.guild() }
            ReviewFeedService.Feed(channel, ReviewFeedPlanner(store), FeedWriter(store, channel))
        }
        ReviewFeedService(
            listOf(BuiltByBitReviewProvider(BuiltByBitClient(stats.fetcher, token, config.marketplace.authScheme))),
            { productCatalog.adminList() },
            ReviewArchive(storedReviews, BuyerBadges(database)),
            feed,
        )
    }

    private val analysis = AnalysisModule(config.guildId, productCatalog)
    private val paste: PasteModule = PasteModule(config.guildId, analysis.fetcher, erasure.operations)
    private val forums: HelpForums? = config.helpForumIds.takeIf { it.isNotEmpty() }?.let {
        HelpForums(config.guildId, it, analysis.fetcher) { discord.guild() }
    }

    private val tickets: TicketModule? = config.tickets?.let {
        TicketModule(
            it, config.guildId, database, AuditedTransactions(database), productCatalog, { discord.guild() },
            punishments, subuserGrants, accessPolicies, stats.store, analysis, erasure.operations, erasure.transcripts,
        )
    }

    // A committed product write drops the cached catalog first, then tells the website, the stats refresher and the showcase.
    private val productService = ProductService(
        AuditedTransactions(database),
        roleReconciler,
        ProductChangeListener {
            catalogCache.invalidate()
            rebuildHook?.changed()
            stats.refresher.changed()
            showcase?.changed()
        },
    )

    private val staffDirectory = StaffDirectory { userId -> discord.memberRoles(userId) }

    private val rejectionAudit: RejectionAudit? = config.api.serviceKeys?.let { RejectionAudit(checkNotNull(staffAuditTrail), Clock.systemUTC()) }

    private val userLookup: UserLookup? =
        staffAuditTrail?.let { UserLookup(database, LicenseStore(database), subuserGrants, punishments, accessPolicies, it, clock) }

    private val staffLists: StaffLists? =
        staffAuditTrail?.let { StaffLists(database, LicenseStore(database), subuserGrants, punishments, it, clock) }

    // The signed API needs the service keys and the staff mapping.
    private val serviceRoutes: List<HttpRoutes> = config.api.serviceKeys?.let { keys ->
        ServiceRoutes.create(
            keys,
            staffDirectory,
            RolePermissions(checkNotNull(config.staff).rolePermissions),
            productService,
            licenseService,
            subuserService,
            checkNotNull(userLookup),
            TicketQueue(database, checkNotNull(staffAuditTrail), clock, { ids -> discord.memberNames(ids) }, config.guildId),
            punishmentService,
            JdaMemberStandings { discord.guild() },
            AuditQuery(AuditLog(database), checkNotNull(staffAuditTrail), clock),
            checkNotNull(staffLists),
            ReviewSearch(storedReviews, checkNotNull(staffAuditTrail), clock),
            ReviewModeration(AuditedTransactions(database), storedReviews, clock),
            ReviewImporter(AuditedTransactions(database), storedReviews, productCatalog, clock),
            MemberSearch(database, JdaMemberDirectory { discord.guild() }, checkNotNull(staffAuditTrail), clock),
            productCatalog,
            checkNotNull(rejectionAudit),
            checkNotNull(staffAuditTrail),
            marketplace?.versions,
            AssetAdminServices(assets.store, assets.grants, assets.checks, assets.storage, config.assets.maxBytes),
            config.api.trustProxy,
            Clock.systemUTC(),
        )
    }.orEmpty()

    private val apiGuard = ApiRateGuard(Clock.systemUTC(), config.api.trustProxy, ApiRateGuard.READ_PER_CLIENT, ApiRateGuard.READ_TOTAL)
    private val routes: List<HttpRoutes> = listOfNotNull(
        HealthRoutes(healthCheck),
        verify?.routes,
        PublicProductRoutes(catalogCache, apiGuard),
        PublicReviewRoutes(storedReviews, productCatalog, apiGuard),
        OpenApiRoutes(apiGuard),
        releaseAnnouncer?.let { announcer ->
            ReleaseWebhookRoutes(
                checkNotNull(config.release).webhookSecret,
                { productCatalog.adminList() },
                releaseClaims,
                announcer::enqueue,
                ApiRateGuard(Clock.systemUTC(), config.api.trustProxy, ApiRateGuard.WRITE_PER_CLIENT, ApiRateGuard.WRITE_TOTAL),
                Clock.systemUTC(),
            )
        },
    ) + serviceRoutes

    // Members opt in to a product's ping role themselves; the menu works without the showcase, which only carries its button.
    private val pingRoles = PingRoles({ productCatalog.adminList() }, JdaGuildRoleGateway { discord.guild() }, RoleChangeLimiter())

    private val commands: CommandRegistry = CommandRegistry().apply {
        register(ForgetMeCommand(config.guildId, erasure::request))
        register(ForgetConfirmCommand(config.guildId, erasure::subjectOf, erasure::confirm, erasure.transcripts::removeReviewed))
        register(ReleasesCommand(pingRoles))
        register(analysis.command)
        register(paste.command)
        buttons.register(paste.buttons)
        SelfService.register(this, database, accessPolicies, healthCheck, clock, config.guildId, punishments)
        buttons.register(PingButton(pingRoles))
        selects.register(PingSelect(pingRoles))
        tickets?.let { module ->
            register(module.command)
            buttons.register(TicketButtons(module.interactions))
            modals.register(TicketModals(module.interactions))
        }
        verify?.let { module ->
            register(module.command)
            buttons.register(module.buttons)
            modals.register(module.modals)
        }
        register(assets.command)
        buttons.register(assets.buttons)
        selects.register(assets.select)
        register(HealthCommand(healthCheck, { discord.gatewayPing() }, BotApplication::class.java.`package`?.implementationVersion ?: "dev"))
        register(AuditCommand(AuditLog(database), productCatalog))
        userLookup?.let { register(LookupCommand(it)) }
        register(LicenseCommand(licenseService, productCatalog, RoleGuard(setOfNotNull(config.customerRoleId))))
        register(PunishCommand(punishmentService, productCatalog))
        register(PardonCommand(punishmentService))
        register(SubuserCommand(subuserService, productCatalog))
        buttons.register(SubuserButtons(subuserService))
        register(FaqCommand(faq, productCatalog::publicProducts))
        register(ProductCommand(productService, productCatalog, RoleGuard(setOfNotNull(config.customerRoleId))))
    }
    private val discord: DiscordService = DiscordService(
        config.discordToken,
        config.guildId,
        commands,
        onMemberJoin = roleReconciler::enqueue,
        onGuildMessage = {
            tickets?.interactions?.onMessage(it)
            forums?.onMessage(it)
        },
        readMessages = tickets != null || forums != null,
    )

    private val jobs: List<ScheduledJob> = listOfNotNull(
        ErasureRetentionJob(erasure),
        config.auditRetentionDays?.let { AuditRetentionJob(database, it) },
        AssetMaintenanceJob(database, assets.storage, clock),
        RoleReconcileJob(roleReconciler, config.reconcileIntervalMinutes),
        ExpiryJob(
            listOf(
                LicenseExpirySweep(
                    database,
                    AuditedTransactions(database),
                    accessPolicies,
                    subuserGrants,
                    directMessages,
                    roleReconciler,
                    LicenseInactiveListener.None,
                    clock,
                ),
                PunishmentSweep(punishments),
            ),
        ),
        staffAuditTrail,
        rejectionAudit,
        stats.job,
        verify?.maintenance,
        showcase?.let { ShowcaseJob(it) },
        releaseAnnouncer?.let { ReleaseRetryJob(releaseClaims, it, clock) },
        reviewFeed?.let { ReviewFeedJob(it, config.marketplace.pollMinutes.minutes) },
    ) + tickets?.jobs.orEmpty() + marketplace?.pollJobs.orEmpty() + listOfNotNull(marketplace?.versionJob)

    private val services: List<Service> = listOfNotNull(
        database,
        staffAuditTrail,
        rebuildHook,
        HttpServer(config.httpHost, config.httpPort, routes),
        analysis,
        paste,
        marketplace,
        discord,
        forums,
        stats,
        showcase,
        releaseAnnouncer,
        tickets,
        verify,
        assets,
        roleReconciler,
        JobScheduler(jobs),
    )
    private val lifecycle = Lifecycle(services)

    init {
        if (config.stats.builtByBitToken == null) logger.info("BuiltByBit verification disabled")
        if (config.release != null && config.stats.builtByBitToken == null) {
            logger.info("Release changelogs come from GitHub: BUILTBYBIT_API_TOKEN is not set")
        }
        if (verify == null) logger.info("Verification disabled: VERIFY_REVIEW_CHANNEL_ID is not set")
        when (val startup = reviewFeedStartup) {
            is ReviewFeedStartup.Off -> logger.info(startup.reason)
            is ReviewFeedStartup.Collect -> logger.info(startup.reason)
            is ReviewFeedStartup.On -> Unit
        }
    }

    /**
     * Blocks until SIGTERM / SIGINT (returns 0) or a failed start (returns 1). The work runs in a child job that the
     * shutdown hook cancels, so the cancellation never fails [runBlocking] itself.
     */
    fun run(): Int = runBlocking {
        var exitCode = 0
        val work = launch {
            try {
                lifecycle.start()
                logger.info("Bot started")
                awaitCancellation()
            } catch (shutdown: CancellationException) {
                logger.info("Shutdown requested")
            } catch (failure: Exception) {
                logger.error("Startup failed", failure)
                exitCode = 1
            }
        }
        thread(start = false, name = "bot-shutdown") {
            work.cancel()
            runBlocking { lifecycle.stop() }
        }.also { Runtime.getRuntime().addShutdownHook(it) }

        work.join()
        exitCode
    }
}
