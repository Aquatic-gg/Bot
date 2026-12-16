package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.discord.ModerationResult
import gg.aquatic.bot.lookup.PunishmentHistory
import gg.aquatic.bot.lookup.UserProfile
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.punishment.MemberStandings
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.PunishRefusal
import gg.aquatic.bot.punishment.PunishResult
import gg.aquatic.bot.punishment.PunishStanding
import gg.aquatic.bot.punishment.Punishment
import gg.aquatic.bot.punishment.PunishmentEndKind
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentService
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.punishment.StandingLookup
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PunishmentRoutesTest {
    private val clock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val trail = RecordingAuditTrail()
    private val lookup = mockk<UserLookup>()
    private val service = mockk<PunishmentService>()
    private val catalog = mockk<ProductCatalog>()
    private var roles: MemberRoles = MemberRoles.Member(setOf(MANAGER_ROLE))
    private var standing: StandingLookup = StandingLookup.Found(CLEAR)

    private val product = Product(
        7, "aqua", "Aqua", 55L, 66L, null, null, ProductStatus.ACTIVE,
        OffsetDateTime.parse("2026-01-01T00:00:00Z"), OffsetDateTime.parse("2026-01-01T00:00:00Z"), emptyList(),
    )
    private val created = Instant.parse("2023-11-14T22:13:20Z")
    private val expiry = created.plus(Duration.ofDays(1))

    private fun ApplicationTestBuilder.serve(perClient: Int = ApiRateGuard.WRITE_PER_CLIENT, total: Int = ApiRateGuard.WRITE_TOTAL) {
        coEvery { catalog.admin("aqua") } returns product
        coEvery { catalog.admin("ghost") } returns null
        val routes = PunishmentRoutes(
            RequestSignature(ServiceKeys(mapOf("site" to SignedCalls.SECRET)), clock),
            ReplayGuard(clock),
            StaffDirectory { roles },
            RolePermissions(mapOf(MANAGER_ROLE to setOf(Permission.PUNISHMENTS_MANAGE), READER_ROLE to setOf(Permission.LICENSES_READ))),
            lookup,
            service,
            MemberStandings { _, _ -> standing },
            catalog,
            RejectionAudit(trail, clock),
            ApiRateGuard(clock, trustProxy = false, perClient = perClient, total = total),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun noServiceCalls() {
        coVerify(exactly = 0) { service.punish(any(), any(), any(), any()) }
        coVerify(exactly = 0) { service.pardon(any(), any(), any()) }
        coVerify(exactly = 0) { lookup.punishments(any(), any(), any(), any()) }
    }

    private fun punishment(type: PunishmentType = PunishmentType.MUTE) = Punishment(41, TARGET, type, null, created, expiry, null, null)

    private fun stored(result: PunishResult, discord: ModerationResult? = null) = PunishmentService.Outcome.Stored(result, discord)

    @Test
    fun `an unsigned write is 401, audited as rejected without an actor, and reaches no service`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, PUNISH, MUTE_BODY, signed = false)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertNull(entry.actorId)
        assertEquals("unknown_key", entry.detail)
        noServiceCalls()
    }

    @Test
    fun `the same signed write twice is refused the second time as a replay and audited`() = testApplication {
        serve()
        coEvery { service.punish(any(), any(), any(), any()) } returns stored(PunishResult.Created(punishment(), 0), ModerationResult.Applied)

        val first = call(HttpMethod.Post, PUNISH, MUTE_BODY)
        val second = call(HttpMethod.Post, PUNISH, MUTE_BODY)

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.Unauthorized, second.status)
        assertEquals("replay", trail.events.single().detail)
        coVerify(exactly = 1) { service.punish(any(), any(), any(), any()) }
    }

    @Test
    fun `without punishments-manage every write is 403 and audited as denied, and listing needs licenses-read`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve()

        val statuses = listOf(
            call(HttpMethod.Post, PUNISH, MUTE_BODY),
            call(HttpMethod.Post, "$PARDON/41/pardon", """{"reason":"for a test"}"""),
        ).map { it.status }
        roles = MemberRoles.Member(setOf(MANAGER_ROLE))
        val list = call(HttpMethod.Get, PUNISH)

        assertEquals(List(2) { HttpStatusCode.Forbidden }, statuses)
        assertEquals(HttpStatusCode.Forbidden, list.status)
        assertEquals(
            listOf(StaffAuditAction.API_WRITE_DENIED, StaffAuditAction.API_WRITE_DENIED, StaffAuditAction.API_READ_DENIED),
            trail.actions(),
        )
        assertEquals(setOf(STAFF), trail.events.map { it.actorId }.toSet())
        assertEquals(setOf("missing_permission"), trail.events.map { it.detail }.toSet())
        noServiceCalls()
    }

    @Test
    fun `past the per-client budget a call is 429 and the refusal is audited as rate_limited`() = testApplication {
        serve(perClient = 1)
        coEvery { service.pardon(any(), any(), any()) } returns stored(PunishResult.Pardoned(punishment(), 0))

        val first = call(HttpMethod.Post, "$PARDON/41/pardon", """{"reason":"for a test"}""")
        val second = call(HttpMethod.Post, "$PARDON/41/pardon", """{"reason":"for another test"}""")

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        assertEquals("60", second.headers["Retry-After"])
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertEquals("rate_limited", entry.detail)
        coVerify(exactly = 1) { service.pardon(any(), any(), any()) }
    }

    @Test
    fun `past the shared total budget a signed call is 429 and audited, and a list is audited as a read`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve(total = 1)
        coEvery { lookup.punishments(any(), any(), any(), any()) } returns PunishmentHistory(TARGET, emptyList(), 0)

        val first = call(HttpMethod.Get, PUNISH)
        val second = call(HttpMethod.Get, PUNISH)

        assertEquals(HttpStatusCode.OK, first.status)
        assertEquals(HttpStatusCode.TooManyRequests, second.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_READ_REJECTED, entry.action)
        assertEquals("rate_limited", entry.detail)
    }

    @Test
    fun `a body over 16 KiB is 413, audited as payload_too_large, and reaches no service`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, PUNISH, """{"reason":"${"x".repeat(17 * 1024)}"}""")

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_REJECTED, entry.action)
        assertEquals("payload_too_large", entry.detail)
        noServiceCalls()
    }

    @Test
    fun `a bad body is 400 naming the field and reaches no service`() = testApplication {
        serve()
        val cases = listOf(
            """{"type":"MUTE","duration":"1d"}""" to "reason",
            """{"reason":"ab","type":"MUTE","duration":"1d"}""" to "reason",
            """{"reason":"for a test","duration":"1d"}""" to "type",
            """{"reason":"for a test","type":"KICK"}""" to "type",
            """{"reason":"for a test","type":"mute"}""" to "type",
            """{"reason":"for a test","type":"MUTE","duration":"5m"}""" to "duration",
            """{"reason":"for a test","type":"MUTE","duration":1}""" to "duration",
            """{"reason":"for a test","type":"WARN","email":"a@b.c"}""" to "email",
            """{"reason":"for a test","type":"WARN","product":"Bad Slug"}""" to "product",
            """{"reason":"for a test","type":"WARN","marketplace":"BUILTBYBIT","paymentRef":"abc"}""" to "marketplace",
            """{"reason":"for a test","type":"BLACKLIST","marketplace":"BUILTBYBIT"}""" to "paymentRef",
            """{"reason":"for a test","type":"BLACKLIST","paymentRef":"abc"}""" to "marketplace",
            """{"reason":"for a test","type":"BLACKLIST","marketplace":"EBAY","paymentRef":"abc"}""" to "marketplace",
            """{"reason":"for a test","type":"BLACKLIST","marketplace":"BUILTBYBIT","paymentRef":"a b"}""" to "paymentRef",
        )

        for ((body, field) in cases) {
            val response = call(HttpMethod.Post, PUNISH, body)
            assertEquals(HttpStatusCode.BadRequest, response.status, body)
            assertEquals("""{"error":"invalid_field","field":"$field"}""", response.bodyAsText(), body)
        }
        assertEquals(HttpStatusCode.BadRequest, call(HttpMethod.Post, PUNISH, "not json").status)
        val badId = call(HttpMethod.Post, "/api/v1/admin/users/0/punishments", MUTE_BODY)
        assertEquals("""{"error":"invalid_field","field":"userId"}""", badId.bodyAsText())
        val badPunishment = call(HttpMethod.Post, "$PARDON/abc/pardon", """{"reason":"for a test"}""")
        assertEquals("""{"error":"invalid_field","field":"punishmentId"}""", badPunishment.bodyAsText())
        noServiceCalls()
    }

    @Test
    fun `an unknown product is 404 and a Discord that cannot be asked is 503, neither reaching the service`() = testApplication {
        serve()

        val ghost = call(HttpMethod.Post, PUNISH, """{"reason":"for a test","type":"WARN","product":"ghost"}""")
        standing = StandingLookup.Unavailable
        val unavailable = call(HttpMethod.Post, PUNISH, MUTE_BODY)
        standing = StandingLookup.UnknownUser
        val unknown = call(HttpMethod.Post, PUNISH, """{"reason":"for another test","type":"MUTE","duration":"1d"}""")

        assertEquals(HttpStatusCode.NotFound, ghost.status)
        assertEquals("""{"error":"discord_unavailable"}""", unavailable.bodyAsText())
        assertEquals(HttpStatusCode.ServiceUnavailable, unavailable.status)
        assertEquals("""{"error":"not_found"}""", unknown.bodyAsText())
        noServiceCalls()
    }

    @Test
    fun `an invoker who left the server is 403 and audited as denied`() = testApplication {
        serve()
        standing = StandingLookup.InvokerGone

        val response = call(HttpMethod.Post, PUNISH, MUTE_BODY)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        val entry = trail.events.single()
        assertEquals(StaffAuditAction.API_WRITE_DENIED, entry.action)
        assertEquals(STAFF, entry.actorId)
        assertEquals("not_staff", entry.detail)
        noServiceCalls()
    }

    @Test
    fun `every refusal of the policy has its own status and code, and the member is never reached`() = testApplication {
        serve()
        val expected = mapOf(
            PunishRefusal.SELF to (HttpStatusCode.Forbidden to """{"error":"self_action"}"""),
            PunishRefusal.BOT to (HttpStatusCode.Forbidden to """{"error":"protected_member"}"""),
            PunishRefusal.ADMINISTRATOR to (HttpStatusCode.Forbidden to """{"error":"protected_member"}"""),
            PunishRefusal.STAFF_NEEDS_ADMIN to (HttpStatusCode.Forbidden to """{"error":"protected_member"}"""),
            PunishRefusal.MUTE_NEEDS_DURATION to (HttpStatusCode.BadRequest to """{"error":"invalid_field","field":"duration"}"""),
            PunishRefusal.MUTE_TOO_LONG to (HttpStatusCode.BadRequest to """{"error":"invalid_field","field":"duration"}"""),
            PunishRefusal.MUTE_NOT_IN_GUILD to (HttpStatusCode.Conflict to """{"error":"not_in_guild"}"""),
            PunishRefusal.MUTE_INVOKER_RANK to (HttpStatusCode.Forbidden to """{"error":"outranked"}"""),
            PunishRefusal.MUTE_BOT_RANK to (HttpStatusCode.Forbidden to """{"error":"outranked"}"""),
        )
        assertEquals(PunishRefusal.entries.toSet(), expected.keys)

        for ((refusal, answer) in expected) {
            coEvery { service.punish(any(), any(), any(), any()) } returns PunishmentService.Outcome.Refused(refusal)
            val response = call(HttpMethod.Post, PUNISH, """{"reason":"for a test of $refusal","type":"MUTE","duration":"1d"}""")
            assertEquals(answer.first, response.status, refusal.toString())
            assertEquals(answer.second, response.bodyAsText(), refusal.toString())
        }
    }

    @Test
    fun `a query cannot change the user being punished or the punishment being pardoned`() = testApplication {
        serve()
        coEvery { service.punish(any(), any(), any(), any()) } returns stored(PunishResult.Created(punishment(), 0), ModerationResult.Applied)
        val ended = punishment().copy(endedAt = created.plusSeconds(60), endKind = PunishmentEndKind.PARDONED)
        coEvery { service.pardon(any(), any(), any()) } returns stored(PunishResult.Pardoned(ended, 1), ModerationResult.Applied)

        val punished = call(HttpMethod.Post, PUNISH, MUTE_BODY, query = "?userId=333")
        val pardoned = call(HttpMethod.Post, "$PARDON/41/pardon", """{"reason":"appeal accepted"}""", query = "?punishmentId=42")

        assertEquals(HttpStatusCode.OK, punished.status)
        assertEquals(HttpStatusCode.OK, pardoned.status)
        coVerify(exactly = 1) {
            service.punish(Actor.Staff(STAFF), any(), PunishmentRequest(TARGET, PunishmentType.MUTE, null, Duration.ofDays(1), null), CLEAR)
        }
        coVerify(exactly = 1) { service.pardon(Actor.Staff(STAFF), any(), 41L) }
    }

    @Test
    fun `a punishment passes the staff actor, reason, request and standing to the service and answers the record and the timeout`() = testApplication {
        serve()
        coEvery { service.punish(any(), any(), any(), any()) } returns stored(PunishResult.Created(punishment(), 0), ModerationResult.Applied)

        val response = call(HttpMethod.Post, PUNISH, MUTE_BODY)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers["Cache-Control"])
        val reason = checkNotNull(Reason.parse("for a test"))
        coVerify(exactly = 1) {
            service.punish(Actor.Staff(STAFF), reason, PunishmentRequest(TARGET, PunishmentType.MUTE, null, Duration.ofDays(1), null), CLEAR)
        }
        assertEquals(
            """{"punishment":{"id":"41","type":"MUTE","productId":null,"createdAt":"$created","expiresAt":"$expiry",""" +
                """"endedAt":null,"endKind":null},"subusers":0,"discord":{"applied":true,"problem":null}}""",
            response.bodyAsText(),
        )
        assertEquals(emptyList(), trail.events)
    }

    @Test
    fun `a refused timeout is reported in the answer, a product and a payment reach the request`() = testApplication {
        serve()
        coEvery { service.punish(any(), any(), any(), any()) } returnsMany listOf(
            stored(PunishResult.Created(punishment(), 0), ModerationResult.Denied("Missing Permissions")),
            stored(PunishResult.PaymentAdded(41)),
        )

        val muted = call(HttpMethod.Post, PUNISH, MUTE_BODY).bodyAsText()
        val blacklisted = call(
            HttpMethod.Post,
            PUNISH,
            """{"reason":"chargeback","type":"BLACKLIST","product":"aqua","marketplace":"BUILTBYBIT","paymentRef":"pay_1"}""",
        ).bodyAsText()

        assertEquals(true, muted.endsWith(""""discord":{"applied":false,"problem":"Missing Permissions"}}"""), muted)
        assertEquals("""{"punishmentId":"41","paymentAdded":true}""", blacklisted)
        val request = PunishmentRequest(TARGET, PunishmentType.BLACKLIST, 7L, null, PaymentRef(Marketplace.BUILTBYBIT, "pay_1"))
        coVerify(exactly = 1) { service.punish(any(), checkNotNull(Reason.parse("chargeback")), request, CLEAR) }
    }

    @Test
    fun `every other result of the store has its own status and code`() = testApplication {
        serve()
        val results = mapOf(
            PunishResult.AlreadyActive(41) to (HttpStatusCode.Conflict to "already_active"),
            PunishResult.PaymentKnown to (HttpStatusCode.Conflict to "nothing_to_change"),
            PunishResult.UnknownProduct to (HttpStatusCode.NotFound to "not_found"),
        )

        for ((result, answer) in results) {
            coEvery { service.punish(any(), any(), any(), any()) } returns stored(result)
            val response = call(HttpMethod.Post, PUNISH, """{"reason":"for a test of $result","type":"WARN"}""")
            assertEquals(answer.first, response.status, result.toString())
            assertEquals("""{"error":"${answer.second}"}""", response.bodyAsText(), result.toString())
        }
    }

    @Test
    fun `a pardon passes the actor, reason and id and answers the ended record, its refusals have their own codes`() = testApplication {
        serve()
        val ended = punishment().copy(endedAt = created.plusSeconds(60), endKind = PunishmentEndKind.PARDONED)
        coEvery { service.pardon(any(), any(), any()) } returns stored(PunishResult.Pardoned(ended, 1), ModerationResult.Applied)

        val response = call(HttpMethod.Post, "$PARDON/41/pardon", """{"reason":"appeal accepted"}""")

        assertEquals(
            """{"punishment":{"id":"41","type":"MUTE","productId":null,"createdAt":"$created","expiresAt":"$expiry",""" +
                """"endedAt":"${created.plusSeconds(60)}","endKind":"PARDONED"},"subusers":1,"discord":{"applied":true,"problem":null}}""",
            response.bodyAsText(),
        )
        coVerify(exactly = 1) { service.pardon(Actor.Staff(STAFF), checkNotNull(Reason.parse("appeal accepted")), 41L) }
        val results = mapOf(
            PunishResult.NotFound to (HttpStatusCode.NotFound to "not_found"),
            PunishResult.NotActive to (HttpStatusCode.Conflict to "not_active"),
            PunishResult.SelfPardon to (HttpStatusCode.Forbidden to "self_action"),
        )
        for ((result, answer) in results) {
            coEvery { service.pardon(any(), any(), any()) } returns stored(result)
            val refused = call(HttpMethod.Post, "$PARDON/41/pardon", """{"reason":"for a test of $result"}""")
            assertEquals(answer.first, refused.status, result.toString())
            assertEquals("""{"error":"${answer.second}"}""", refused.bodyAsText(), result.toString())
        }
    }

    @Test
    fun `the list answers the history with the count of older ones and is never cached`() = testApplication {
        roles = MemberRoles.Member(setOf(READER_ROLE))
        serve()
        val product = UserProfile.ProductRef(7, "aqua", "Aqua")
        val history = PunishmentHistory(
            TARGET,
            listOf(PunishmentHistory.Past(41, PunishmentType.WARN, product, created, null, created.plusSeconds(5), PunishmentEndKind.PARDONED)),
            3,
        )
        coEvery { lookup.punishments(any(), any(), any(), any()) } returns history

        val response = call(HttpMethod.Get, PUNISH)

        assertEquals("no-store", response.headers["Cache-Control"])
        assertEquals(
            """{"userId":"$TARGET","punishments":[{"id":"41","type":"WARN","product":{"id":"7","slug":"aqua","name":"Aqua"},""" +
                """"createdAt":"$created","expiresAt":null,"endedAt":"${created.plusSeconds(5)}","endKind":"PARDONED"}],"older":3}""",
            response.bodyAsText(),
        )
        coVerify(exactly = 1) { lookup.punishments(Actor.Staff(STAFF), setOf(READER_ROLE), TARGET, "/api/v1/admin/users/{userId}/punishments") }
    }

    @Test
    fun `a failing service is 500 and does not leak the failure`() = testApplication {
        serve()
        coEvery { service.pardon(any(), any(), any()) } throws IllegalStateException("database password is hunter2")

        val response = call(HttpMethod.Post, "$PARDON/41/pardon", """{"reason":"for a test"}""")

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals("""{"error":"internal"}""", response.bodyAsText())
    }

    private companion object {
        const val MANAGER_ROLE = 10L
        const val READER_ROLE = 11L
        const val TARGET = 222222222222222222L
        const val PUNISH = "/api/v1/admin/users/$TARGET/punishments"
        const val PARDON = "/api/v1/admin/punishments"
        const val MUTE_BODY = """{"reason":"for a test","type":"MUTE","duration":"1d"}"""
        val CLEAR = PunishStanding(
            targetIsBot = false,
            targetInGuild = true,
            targetIsAdmin = false,
            targetIsStaff = false,
            invokerIsAdmin = false,
            invokerOutranks = true,
            botOutranks = true,
        )
    }
}
