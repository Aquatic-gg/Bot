package gg.aquatic.bot.panel

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.config.PanelConfig
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.panel.audit.PanelAuditTrail
import gg.aquatic.bot.panel.audit.PanelAuditor
import gg.aquatic.bot.panel.auth.DiscordOAuth
import gg.aquatic.bot.panel.auth.LoginRateLimiter
import gg.aquatic.bot.panel.auth.LoginStates
import gg.aquatic.bot.panel.auth.RolePermissions
import gg.aquatic.bot.panel.auth.StaffDirectory
import gg.aquatic.bot.panel.screen.DashboardScreen
import gg.aquatic.bot.panel.screen.ProductsScreen
import gg.aquatic.bot.panel.screen.SessionsScreen
import gg.aquatic.bot.panel.session.SessionStore
import gg.aquatic.bot.panel.session.SessionSweepJob
import gg.aquatic.bot.panel.web.PanelSessionGate
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductService
import gg.aquatic.bot.schedule.ScheduledJob
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * The staff panel as one service: it owns the Discord HTTP client and the in-memory state, and hands the composition
 * root its [routes] and [sweepJob]. Add a feature by adding a [PanelScreen] to [screens].
 */
class Panel(
    private val config: PanelConfig,
    directory: StaffDirectory,
    trail: PanelAuditTrail,
    clock: Clock,
    productService: ProductService,
    productCatalog: ProductCatalog,
    private val httpClient: HttpClient = discordClient(),
) : Service {
    override val name = "panel"

    private val store = SessionStore(clock)
    private val states = LoginStates(clock)
    private val auditor = PanelAuditor(trail, clock)
    private val screens: List<PanelScreen> = listOf(
        DashboardScreen(),
        SessionsScreen(store, auditor),
        ProductsScreen(productService, productCatalog),
    )

    val routes: HttpRoutes = PanelRoutes(
        config = config,
        oauth = DiscordOAuth(httpClient, config),
        store = store,
        states = states,
        limiter = LoginRateLimiter(clock),
        directory = directory,
        auditor = auditor,
        gate = PanelSessionGate(store, directory, RolePermissions(config.rolePermissions), auditor, clock),
        screens = screens,
    )

    val sweepJob: ScheduledJob = SessionSweepJob(store, states)

    override suspend fun start() {
        if (config.proxyLikelyUntrusted) {
            LoggerFactory.getLogger(Panel::class.java).warn(
                "PANEL_BASE_URL is https but PANEL_TRUST_PROXY is off: behind a reverse proxy every visitor shares " +
                    "the proxy's address and the login rate limit. Set PANEL_TRUST_PROXY=true when a proxy sits in front.",
            )
        }
    }

    override suspend fun stop() {
        httpClient.close()
        store.clear()
        states.clear()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 5_000L
        const val REQUEST_TIMEOUT_MILLIS = 10_000L

        fun discordClient() = HttpClient(CIO) {
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MILLIS
                requestTimeoutMillis = REQUEST_TIMEOUT_MILLIS
            }
        }
    }
}
