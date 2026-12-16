package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditEntry
import gg.aquatic.bot.audit.AuditFilter
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.discord.MemberModeration
import gg.aquatic.bot.discord.ModerationResult
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.punishment.MemberStandings
import gg.aquatic.bot.punishment.PunishStanding
import gg.aquatic.bot.punishment.Punishment
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentEndKind
import gg.aquatic.bot.punishment.PunishmentRequest
import gg.aquatic.bot.punishment.PunishmentService
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.PunishmentType
import gg.aquatic.bot.punishment.StandingLookup
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The signed punishment routes on a real database with the store the application wires; Discord is a recorder. */
@Tag("integration")
class PunishmentApiIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val apiClock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val staffTrail = RecordingAuditTrail()
    private val reconcile = ReconcileTrigger { fixture.reconciled += it }
    private val timeouts = mutableListOf<Pair<Long, Duration>>()
    private val cleared = mutableListOf<Long>()
    private val moderation = object : MemberModeration {
        override suspend fun timeout(userId: Long, duration: Duration, reason: String): ModerationResult {
            assertWriteCommitted(userId)
            timeouts += userId to duration
            return ModerationResult.Applied
        }

        override suspend fun clearTimeout(userId: Long, reason: String): ModerationResult {
            assertWriteCommitted(userId)
            cleared += userId
            return ModerationResult.Applied
        }
    }
    private val punishments = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(reconcile, fixture.dms, LicenseInactiveListener.None),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        clock,
    )
    private val lookup = UserLookup(fixture.database, fixture.licenses, fixture.grants, punishments, fixture.policies, staffTrail, clock)
    private val clear = PunishStanding(
        targetIsBot = false,
        targetInGuild = true,
        targetIsAdmin = false,
        targetIsStaff = false,
        invokerIsAdmin = false,
        invokerOutranks = true,
        botOutranks = true,
    )

    private fun ApplicationTestBuilder.serve() {
        val routes = PunishmentRoutes(
            RequestSignature(ServiceKeys(mapOf(SignedCalls.KEY to SignedCalls.SECRET)), apiClock),
            ReplayGuard(apiClock),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(mapOf(ROLE to setOf(Permission.LICENSES_READ, Permission.PUNISHMENTS_MANAGE))),
            lookup,
            PunishmentService(punishments, moderation),
            MemberStandings { _, _ -> StandingLookup.Found(clear) },
            ProductCatalog(fixture.database),
            RejectionAudit(staffTrail, apiClock),
            ApiRateGuard(apiClock, trustProxy = false, perClient = ApiRateGuard.WRITE_PER_CLIENT, total = ApiRateGuard.WRITE_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun stored(user: Long): List<Punishment> =
        runBlocking { fixture.database.transaction { punishments.historyOf(this, user, 50).first } }

    private fun trail(user: Long): List<AuditEntry> = runBlocking { AuditLog(fixture.database).search(AuditFilter(userId = user), 50).entries }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `a suspension over the API is stored with its expiry and audited with the staff member and the reason`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, "$USERS/$TARGET/punishments", """{"reason":"chargeback on the order","type":"LICENSE_SUSPEND","duration":"7d"}""")

        assertEquals(HttpStatusCode.OK, response.status)
        val row = stored(TARGET).single()
        assertEquals(PunishmentType.LICENSE_SUSPEND, row.type)
        assertEquals(clock.instant().plus(Duration.ofDays(7)), row.expiresAt)
        assertEquals(row.id.toString(), json(response.bodyAsText()).getValue("punishment").jsonObject.getValue("id").jsonPrimitive.content)
        val entry = trail(TARGET).single { it.action.value == "punishment.create" }
        assertEquals(Actor.Staff(STAFF), entry.actor)
        assertEquals("chargeback on the order", entry.reason)
        assertEquals(emptyList(), timeouts)
    }

    @Test
    fun `a mute over the API is stored and then timed out in Discord`() = testApplication {
        serve()

        val response = call(HttpMethod.Post, "$USERS/$TARGET/punishments", """{"reason":"spamming the support channel","type":"MUTE","duration":"2h"}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, stored(TARGET).size)
        assertEquals(listOf(TARGET to Duration.ofHours(2)), timeouts)
        assertEquals(true, json(response.bodyAsText()).getValue("discord").jsonObject.getValue("applied").jsonPrimitive.content.toBoolean())
    }

    @Test
    fun `a shorter mute on another product cannot shorten the guild timeout`() = testApplication {
        fixture.product("crates")
        fixture.product("menus")
        serve()
        val path = "$USERS/$TARGET/punishments"
        val first = call(HttpMethod.Post, path, """{"reason":"first mute","type":"MUTE","product":"crates","duration":"8h"}""")
        assertEquals(HttpStatusCode.OK, first.status)
        clock.advance(Duration.ofHours(1))

        val second = call(HttpMethod.Post, path, """{"reason":"new mute","type":"MUTE","product":"menus","duration":"2h"}""")
        val duplicate = call(HttpMethod.Post, path, """{"reason":"duplicate mute","type":"MUTE","product":"menus","duration":"1h"}""")
        val id = json(second.bodyAsText()).getValue("punishment").jsonObject.getValue("id").jsonPrimitive.content
        val pardon = call(HttpMethod.Post, "$PUNISHMENTS/$id/pardon", """{"reason":"second appeal"}""")

        assertEquals(HttpStatusCode.Conflict, duplicate.status)
        assertEquals(HttpStatusCode.OK, pardon.status)
        assertEquals(listOf(TARGET to Duration.ofHours(8), TARGET to Duration.ofHours(7), TARGET to Duration.ofHours(7)), timeouts)
        assertEquals(emptyList(), cleared)
        assertEquals(2, trail(TARGET).count { it.action.value == "punishment.create" })
    }

    @Test
    fun `pardoning a longer global mute falls back to the remaining product time`() = testApplication {
        fixture.product()
        serve()
        val path = "$USERS/$TARGET/punishments"
        val first = call(HttpMethod.Post, path, """{"reason":"product mute","type":"MUTE","product":"crates","duration":"3h"}""")
        assertEquals(HttpStatusCode.OK, first.status)
        val global = call(HttpMethod.Post, path, """{"reason":"longer mute","type":"MUTE","duration":"1d"}""")
        val id = json(global.bodyAsText()).getValue("punishment").jsonObject.getValue("id").jsonPrimitive.content
        clock.advance(Duration.ofHours(2))

        val pardon = call(HttpMethod.Post, "$PUNISHMENTS/$id/pardon", """{"reason":"appeal accepted"}""")

        assertEquals(HttpStatusCode.OK, pardon.status)
        assertEquals(listOf(TARGET to Duration.ofHours(3), TARGET to Duration.ofDays(1), TARGET to Duration.ofHours(1)), timeouts)
        assertEquals(emptyList(), cleared)
    }

    @Test
    fun `a longer mute committed during disconnect still extends the guild timeout`() = runBlocking<Unit> {
        val service = PunishmentService(punishments, moderation)
        val staff = Actor.Staff(STAFF)
        val reason = checkNotNull(Reason.parse("staff decision"))
        val shorter = PunishmentRequest(TARGET, PunishmentType.MUTE, fixture.product(), Duration.ofHours(1))
        service.punish(staff, reason, shorter, clear)

        disconnectDuringWrite {
            service.punish(staff, reason, shorter.copy(productId = null, duration = Duration.ofHours(8)), clear)
        }

        assertEquals(2, stored(TARGET).size)
        assertEquals(listOf(TARGET to Duration.ofHours(1), TARGET to Duration.ofHours(8)), timeouts)
        assertEquals(emptyList(), cleared)
    }

    @Test
    fun `the last pardon committed during disconnect still clears the guild timeout`() = runBlocking<Unit> {
        val service = PunishmentService(punishments, moderation)
        val staff = Actor.Staff(STAFF)
        val reason = checkNotNull(Reason.parse("staff decision"))
        service.punish(staff, reason, PunishmentRequest(TARGET, PunishmentType.MUTE, null, Duration.ofHours(1)), clear)
        val id = stored(TARGET).single().id

        disconnectDuringWrite { service.pardon(staff, reason, id) }

        assertEquals(PunishmentEndKind.PARDONED, stored(TARGET).single().endKind)
        assertEquals(listOf(TARGET), cleared)
    }

    private fun assertWriteCommitted(userId: Long) {
        fixture.openObserver().use { observer ->
            observer.createStatement().use { statement ->
                statement.executeQuery("SELECT pg_try_advisory_xact_lock(hashtextextended('punishment_user:$userId', 0))").use {
                    assertTrue(it.next() && it.getBoolean(1), "Discord called with the member write lock held")
                }
            }
        }
    }

    private suspend fun disconnectDuringWrite(change: suspend () -> Unit) = coroutineScope {
        fixture.openObserver().use { blocker ->
            blocker.autoCommit = false
            blocker.createStatement().use {
                it.execute("SELECT pg_advisory_xact_lock(hashtextextended('punishment_user:$TARGET', 0))")
            }
            val caller = launch(start = CoroutineStart.UNDISPATCHED) { change() }
            fixture.awaitLockWait()
            caller.cancel()
            blocker.rollback()
            caller.join()
            assertTrue(caller.isCancelled)
        }
    }

    @Test
    fun `a delayed Discord update cannot overwrite a concurrent committed pardon`() = runBlocking<Unit> {
        val inFlight = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val effects = mutableListOf<String>()
        val discord = object : MemberModeration {
            override suspend fun timeout(userId: Long, duration: Duration, reason: String): ModerationResult {
                inFlight.complete(Unit)
                finish.await()
                effects += "set"
                return ModerationResult.Applied
            }

            override suspend fun clearTimeout(userId: Long, reason: String): ModerationResult {
                effects += "clear"
                return ModerationResult.Applied
            }
        }
        val service = PunishmentService(punishments, discord)
        val staff = Actor.Staff(STAFF)
        val reason = checkNotNull(Reason.parse("staff decision"))
        val request = PunishmentRequest(TARGET, PunishmentType.MUTE, null, Duration.ofHours(1))
        val mute = async { service.punish(staff, reason, request, clear) }
        withTimeout(10_000) { inFlight.await() }
        val id = stored(TARGET).single().id
        val pardon = async { service.pardon(staff, reason, id) }

        // The second write must commit even while the first Discord request is suspended.
        try {
            withTimeout(10_000) {
                while (fixture.database.transaction { punishments.historyOf(this, TARGET, 1).first.single().endedAt } == null) {
                    yield()
                }
            }
        } finally {
            finish.complete(Unit)
        }
        mute.await()
        assertEquals(ModerationResult.Applied, pardon.await().discord)
        assertEquals(listOf("set", "clear"), effects)
    }

    @Test
    fun `a pardon over the API ends the punishment and audits the staff member and the reason`() = testApplication {
        serve()
        val created = call(HttpMethod.Post, "$USERS/$TARGET/punishments", """{"reason":"abusive in a ticket","type":"MUTE","duration":"1d"}""")
        val id = json(created.bodyAsText()).getValue("punishment").jsonObject.getValue("id").jsonPrimitive.content

        val response = call(HttpMethod.Post, "$PUNISHMENTS/$id/pardon", """{"reason":"appeal accepted"}""")

        assertEquals(HttpStatusCode.OK, response.status)
        val row = stored(TARGET).single()
        assertEquals(PunishmentEndKind.PARDONED, row.endKind)
        val answered = json(response.bodyAsText()).getValue("punishment").jsonObject
        assertEquals("PARDONED", answered.getValue("endKind").jsonPrimitive.content)
        assertNotNull(row.endedAt)
        assertEquals(row.endedAt?.truncatedTo(ChronoUnit.MILLIS), Instant.parse(answered.getValue("endedAt").jsonPrimitive.content).truncatedTo(ChronoUnit.MILLIS))
        val entry = trail(TARGET).single { it.action.value == "punishment.pardon" }
        assertEquals(Actor.Staff(STAFF), entry.actor)
        assertEquals("appeal accepted", entry.reason)
        assertEquals(listOf(TARGET), cleared)
        val again = call(HttpMethod.Post, "$PUNISHMENTS/$id/pardon", """{"reason":"appeal accepted twice"}""")
        assertEquals(HttpStatusCode.Conflict, again.status)
        assertEquals("""{"error":"not_active"}""", again.bodyAsText())
    }

    @Test
    fun `punishing or pardoning oneself is 403 and writes nothing`() = testApplication {
        serve()

        val own = call(HttpMethod.Post, "$USERS/$STAFF/punishments", """{"reason":"testing the rules","type":"WARN"}""")

        assertEquals(HttpStatusCode.Forbidden, own.status)
        assertEquals("""{"error":"self_action"}""", own.bodyAsText())
        assertEquals(emptyList(), stored(STAFF))
        assertEquals(emptyList(), trail(STAFF))
        val warned = call(HttpMethod.Post, "$USERS/$TARGET/punishments", """{"reason":"a warning for later","type":"WARN"}""")
        assertEquals(HttpStatusCode.OK, warned.status)
    }

    @Test
    fun `an active duplicate is 409 already_active and an unknown punishment is 404`() = testApplication {
        serve()
        val body = """{"reason":"first suspension","type":"LICENSE_SUSPEND"}"""
        assertEquals(HttpStatusCode.OK, call(HttpMethod.Post, "$USERS/$TARGET/punishments", body).status)

        val again = call(HttpMethod.Post, "$USERS/$TARGET/punishments", """{"reason":"second suspension","type":"LICENSE_SUSPEND"}""")
        val unknown = call(HttpMethod.Post, "$PUNISHMENTS/987654/pardon", """{"reason":"nothing to lift"}""")

        assertEquals("""{"error":"already_active"}""", again.bodyAsText())
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertEquals(1, stored(TARGET).size)
    }

    @Test
    fun `the list returns active and ended punishments newest first and records the access`() = testApplication {
        serve()
        val first = call(HttpMethod.Post, "$USERS/$TARGET/punishments", """{"reason":"first warning given","type":"WARN"}""")
        val id = json(first.bodyAsText()).getValue("punishment").jsonObject.getValue("id").jsonPrimitive.content
        call(HttpMethod.Post, "$PUNISHMENTS/$id/pardon", """{"reason":"warning withdrawn"}""")
        call(HttpMethod.Post, "$USERS/$TARGET/punishments", """{"reason":"second warning given","type":"MUTE","duration":"1d"}""")

        val response = call(HttpMethod.Get, "$USERS/$TARGET/punishments")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = json(response.bodyAsText())
        val rows = body.getValue("punishments").jsonArray.map { it.jsonObject }
        assertEquals(listOf("MUTE", "WARN"), rows.map { it.getValue("type").jsonPrimitive.content })
        assertEquals(listOf("null", "PARDONED"), rows.map { it.getValue("endKind").jsonPrimitive.content })
        assertEquals("0", body.getValue("older").jsonPrimitive.content)
        val access = staffTrail.of(StaffAuditAction.PUNISHMENT_LIST).single()
        assertEquals(STAFF, access.actorId)
        assertEquals(TARGET, access.subjectId)
        assertTrue(rows.all { "paymentRef" !in it && "reason" !in it })
    }

    private companion object {
        const val ROLE = 10L
        const val TARGET = 4000L
        const val USERS = "/api/v1/admin/users"
        const val PUNISHMENTS = "/api/v1/admin/punishments"
    }
}
