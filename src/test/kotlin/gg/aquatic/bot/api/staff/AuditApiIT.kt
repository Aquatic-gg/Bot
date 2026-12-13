package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditQuery
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.product.ProductCatalog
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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Tag
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** The signed audit search on a real database: what comes back is what `/audit` shows, and a read is recorded. */
@Tag("integration")
class AuditApiIT {
    private val fixture = ExpiryFixture()
    private val apiClock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val staffTrail = RecordingAuditTrail()
    private val reason = checkNotNull(Reason.parse("because tests"))

    private fun ApplicationTestBuilder.serve() {
        val routes = AuditRoutes(
            RequestSignature(ServiceKeys(mapOf(SignedCalls.KEY to SignedCalls.SECRET)), apiClock),
            ReplayGuard(apiClock),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(mapOf(ROLE to setOf(Permission.AUDIT_READ))),
            AuditQuery(AuditLog(fixture.database), staffTrail, apiClock),
            ProductCatalog(fixture.database),
            RejectionAudit(staffTrail, apiClock),
            ApiRateGuard(apiClock, trustProxy = false, perClient = ApiRateGuard.READ_PER_CLIENT, total = ApiRateGuard.READ_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun write(actor: Long, member: Long, after: Snapshot? = null) = runBlocking {
        fixture.audited.write(Actor.Staff(actor), reason) { scope ->
            scope.record(AuditAction("punishment.create"), AuditTarget(AuditTargetKind.USER, scope.subject(member)), null, after, scope.subject(member))
        }
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `a row with a snapshot comes back with the changed key names only, no value and no subject id`() = testApplication {
        serve()
        write(STAFF, MEMBER, Snapshot(mapOf("expires_at" to "2030-01-01T00:00:00Z")))

        val response = call(HttpMethod.Post, SEARCH, """{"userId":"$MEMBER"}""")

        assertEquals(HttpStatusCode.OK, response.status)
        val text = response.bodyAsText()
        val row = json(text).getValue("entries").jsonArray.single().jsonObject
        assertEquals(listOf("expires_at"), row.getValue("changedKeys").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("because tests", row.getValue("reason").jsonPrimitive.content)
        assertEquals(STAFF.toString(), row.getValue("actor").jsonObject.getValue("userId").jsonPrimitive.content)
        assertEquals(MEMBER.toString(), row.getValue("target").jsonObject.getValue("userId").jsonPrimitive.content)
        assertFalse("2030" in text)
        assertFalse("affected" in text)
        assertEquals(setOf("id", "occurredAt", "actor", "action", "reason", "changedKeys", "target"), row.keys)
        assertEquals(setOf("kind", "userId"), row.getValue("target").jsonObject.keys)
        assertEquals(setOf("kind", "userId"), row.getValue("actor").jsonObject.keys)
        assertEquals(setOf("entries", "nextBefore"), json(text).keys)
    }

    @Test
    fun `an erased staff member shows as an empty actor and the read is recorded as an access`() = testApplication {
        serve()
        write(OTHER_STAFF, MEMBER)
        runBlocking { fixture.database.transaction { exec("UPDATE subjects SET discord_user_id = NULL WHERE discord_user_id = $OTHER_STAFF") } }

        val response = call(HttpMethod.Post, SEARCH, """{"userId":"$MEMBER"}""")

        assertEquals(JsonNull, json(response.bodyAsText()).getValue("entries").jsonArray.single().jsonObject.getValue("actor"))
        val access = staffTrail.of(StaffAuditAction.AUDIT_READ).single()
        assertEquals(STAFF, access.actorId)
        assertEquals(MEMBER, access.subjectId)
        assertEquals("user", access.detail)
    }

    @Test
    fun `pages by the keyset walk every entry once and a search by actor finds the staff member's own entries`() = testApplication {
        serve()
        repeat(3) { write(STAFF, MEMBER) }
        write(OTHER_STAFF, MEMBER)

        val first = json(call(HttpMethod.Post, SEARCH, """{"actorId":"$STAFF","limit":2}""").bodyAsText())
        val next = first.getValue("nextBefore").jsonPrimitive.content
        val second = json(call(HttpMethod.Post, SEARCH, """{"actorId":"$STAFF","limit":2,"before":"$next"}""").bodyAsText())

        val ids = (first.getValue("entries").jsonArray + second.getValue("entries").jsonArray).map { it.jsonObject.getValue("id").jsonPrimitive.content }
        assertEquals(3, ids.size)
        assertEquals(3, ids.toSet().size)
        assertEquals(ids.sortedByDescending { it.toLong() }, ids)
        assertIs<JsonNull>(second.getValue("nextBefore"))
    }

    private companion object {
        const val ROLE = 10L
        const val MEMBER = 5000L
        const val OTHER_STAFF = 6000L
        const val SEARCH = "/api/v1/admin/audit/search"
    }
}
