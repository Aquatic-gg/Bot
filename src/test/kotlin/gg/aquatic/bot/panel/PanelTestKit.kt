package gg.aquatic.bot.panel

import gg.aquatic.bot.config.PanelConfig
import gg.aquatic.bot.panel.audit.PanelAuditor
import gg.aquatic.bot.panel.auth.DiscordOAuth
import gg.aquatic.bot.panel.auth.LoginRateLimiter
import gg.aquatic.bot.panel.auth.LoginStates
import gg.aquatic.bot.panel.auth.MemberRoles
import gg.aquatic.bot.panel.auth.Permission
import gg.aquatic.bot.panel.auth.RolePermissions
import gg.aquatic.bot.panel.auth.StaffDirectory
import gg.aquatic.bot.panel.screen.DashboardScreen
import gg.aquatic.bot.panel.screen.SessionsScreen
import gg.aquatic.bot.panel.session.NewSession
import gg.aquatic.bot.panel.session.SessionStore
import gg.aquatic.bot.panel.web.PanelCookies
import gg.aquatic.bot.panel.web.PanelSessionGate
import gg.aquatic.bot.testkit.FakeDiscord
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The panel wired like production but with a fake Discord, a controllable clock and a map as the guild's member list.
 * Roles: [STAFF_ROLE] holds the dashboard, [ADMIN_ROLE] holds the dashboard and session management, anything else maps to nothing.
 */
class PanelTestKit(
    val config: PanelConfig = configFor("https://panel.example"),
    screens: (SessionStore, PanelAuditor) -> List<PanelScreen> = { store, auditor ->
        listOf(DashboardScreen(), SessionsScreen(store, auditor))
    },
) {
    val clock = MutableClock()
    val discord = FakeDiscord()
    val audit = RecordingAuditTrail()
    val members = ConcurrentHashMap<Long, MemberRoles>()
    val directoryCalls = AtomicInteger()
    val store = SessionStore(clock)

    private val rolePermissions = RolePermissions(config.rolePermissions)
    private val auditor = PanelAuditor(audit, clock)
    private val directory = StaffDirectory {
        directoryCalls.incrementAndGet()
        members[it] ?: MemberRoles.NotMember
    }
    private val screens = screens(store, auditor)

    /** Installs the panel into [builder] and returns a client that does not follow redirects. */
    fun start(builder: ApplicationTestBuilder): HttpClient = with(builder) {
        externalServices { hosts("https://discord.com") { discord.install(this) } }
        val routes = PanelRoutes(
            config = config,
            oauth = DiscordOAuth(createClient { }, config),
            store = store,
            states = LoginStates(clock),
            limiter = LoginRateLimiter(clock),
            directory = directory,
            auditor = auditor,
            gate = PanelSessionGate(store, directory, rolePermissions, auditor, clock),
            screens = screens,
        )
        application { routing { with(routes) { install() } } }
        createClient { followRedirects = false }
    }

    /** A live session for [userId] holding [roleIds], and the same roles in the member list so a re-check agrees. */
    fun loggedIn(userId: Long = STAFF_USER, roleIds: Set<Long> = setOf(ADMIN_ROLE)): NewSession {
        members[userId] = MemberRoles.Member(roleIds)
        return store.create(userId, rolePermissions.staffRoles(roleIds), rolePermissions.permissionsFor(roleIds))
    }

    suspend fun get(client: HttpClient, path: String, cookies: String? = null, htmx: Boolean = false): HttpResponse =
        client.get(path) {
            cookies?.let { header(HttpHeaders.Cookie, it) }
            if (htmx) header("HX-Request", "true")
        }

    suspend fun post(
        client: HttpClient,
        path: String,
        session: NewSession?,
        csrf: String? = session?.session?.csrfToken,
        origin: String? = null,
        form: Map<String, String>? = null,
    ): HttpResponse = client.post(path) {
        session?.let { header(HttpHeaders.Cookie, sessionCookie(it.cookie)) }
        csrf?.let { header("X-CSRF-Token", it) }
        origin?.let { header(HttpHeaders.Origin, it) }
        form?.let { fields -> setBody(FormDataContent(Parameters.build { fields.forEach { (name, value) -> append(name, value) } })) }
    }

    /** The full `Set-Cookie` line for [name], or null. */
    fun setCookie(response: HttpResponse, name: String): String? =
        response.headers.getAll(HttpHeaders.SetCookie)?.firstOrNull { it.startsWith("$name=") }

    fun cookieValue(response: HttpResponse, name: String): String? =
        setCookie(response, name)?.substringAfter('=')?.substringBefore(';')?.takeIf { it.isNotEmpty() }

    companion object {
        const val STAFF_USER = 123L
        const val STAFF_ROLE = 10L
        const val ADMIN_ROLE = 20L
        const val OUTSIDER_ROLE = 99L

        fun configFor(baseUrl: String) = PanelConfig(
            baseUrl = baseUrl,
            clientId = 42L,
            clientSecret = "s3cr3t-value",
            rolePermissions = mapOf(
                STAFF_ROLE to setOf(Permission.DASHBOARD_VIEW),
                ADMIN_ROLE to setOf(Permission.DASHBOARD_VIEW, Permission.SESSIONS_MANAGE),
            ),
        )

        fun sessionCookie(value: String) = "${PanelCookies.SESSION}=$value"
    }
}
