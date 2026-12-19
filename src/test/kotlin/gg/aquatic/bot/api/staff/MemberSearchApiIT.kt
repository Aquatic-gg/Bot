package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.staff.SignedCalls.STAFF
import gg.aquatic.bot.api.staff.SignedCalls.call
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.config.ServiceKeys
import gg.aquatic.bot.lookup.MemberSearch
import gg.aquatic.bot.staff.DirectoryMember
import gg.aquatic.bot.staff.MemberRoles
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.testkit.FakeMemberDirectory
import gg.aquatic.bot.testkit.MutableClock
import gg.aquatic.bot.testkit.RecordingAuditTrail
import gg.aquatic.bot.ticket.OpenResult
import gg.aquatic.bot.ticket.TicketFixtures
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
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
import kotlin.test.assertTrue

/** The signed member search on a real database with a fake guild directory: the database decides who may be returned. */
@Tag("integration")
class MemberSearchApiIT {
    private val fixtures = TicketFixtures()
    private val apiClock = MutableClock(Instant.ofEpochSecond(1_700_000_000))
    private val directory = FakeMemberDirectory()
    private val staffTrail = RecordingAuditTrail()
    private val store = fixtures.store(maxOpen = 10)
    private val crates = fixtures.product("crates")

    private fun ApplicationTestBuilder.serve() {
        val routes = MemberSearchRoutes(
            RequestSignature(ServiceKeys(mapOf(SignedCalls.KEY to SignedCalls.SECRET)), apiClock),
            ReplayGuard(apiClock),
            StaffDirectory { MemberRoles.Member(setOf(ROLE)) },
            RolePermissions(mapOf(ROLE to setOf(Permission.LICENSES_READ))),
            MemberSearch(fixtures.database, directory, staffTrail, apiClock),
            RejectionAudit(staffTrail, apiClock),
            ApiRateGuard(apiClock, trustProxy = false, perClient = ApiRateGuard.READ_PER_CLIENT, total = ApiRateGuard.READ_TOTAL),
        )
        application { routing { with(routes) { install() } } }
    }

    private fun subject(discordId: Long) = runBlocking {
        fixtures.database.transaction { exec("INSERT INTO subjects (discord_user_id) VALUES ($discordId) ON CONFLICT DO NOTHING") }
    }

    private fun ticketActivity(opener: Long, at: String) = runBlocking {
        val ticket = assertIs<OpenResult.Opened>(store.open(fixtures.newTicket(opener, crates))).ticket
        fixtures.database.transaction { exec("UPDATE tickets SET last_activity_at = '$at' WHERE id = ${ticket.id}") }
    }

    private fun auditActivity(member: Long) = runBlocking {
        fixtures.audited.write(Actor.Staff(OTHER_STAFF), fixtures.reason) { scope ->
            scope.record(AuditAction("punishment.create"), AuditTarget(AuditTargetKind.USER, scope.subject(member)), null, null, member)
        }
    }

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private suspend fun ApplicationTestBuilder.members(query: String): List<JsonObject> {
        val response = call(HttpMethod.Post, SEARCH, """{"query":"$query"}""")
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        return json(response.bodyAsText()).jsonObject.getValue("members").jsonArray.map { it.jsonObject }
    }

    private fun List<JsonObject>.ids() = map { it.getValue("id").jsonPrimitive.content }

    @Test
    fun `a name prefix finds the member by their Discord name and a stranger of the guild is not returned`() = testApplication {
        serve()
        subject(1001)
        directory.members = listOf(DirectoryMember(1001, "Alice", "https://cdn.example/alice.png"), DirectoryMember(1002, "Alina", AVATAR))

        val found = members("ali")

        assertEquals(listOf("1001"), found.ids())
        assertEquals("Alice", found.single().getValue("name").jsonPrimitive.content)
        assertEquals("https://cdn.example/alice.png", found.single().getValue("avatarUrl").jsonPrimitive.content)
        assertEquals(setOf("id", "name", "avatarUrl", "lastActivityAt"), found.single().keys)
        assertEquals(JsonNull, found.single().getValue("lastActivityAt"))
    }

    @Test
    fun `an id prefix finds members by id, a member who left has no name and a prefix with a leading zero finds none`() = testApplication {
        serve()
        subject(123456789012345678)
        subject(1234567)
        subject(2234567)
        directory.members = listOf(DirectoryMember(1234567, "Present", "https://cdn.example/p.png"))

        val found = members("123456")

        assertEquals(setOf("123456789012345678", "1234567"), found.ids().toSet())
        val left = found.single { it.getValue("id").jsonPrimitive.content == "123456789012345678" }
        assertEquals(JsonNull, left.getValue("name"))
        assertEquals(JsonNull, left.getValue("avatarUrl"))
        assertEquals("Present", found.single { it.getValue("id").jsonPrimitive.content == "1234567" }.getValue("name").jsonPrimitive.content)
        assertEquals(emptyList(), members("012345").ids())
        assertEquals(emptyList(), members("99999999999999999999").ids())
    }

    @Test
    fun `no match is an empty list`() = testApplication {
        serve()
        subject(1001)
        directory.members = listOf(DirectoryMember(1001, "Alice", AVATAR))

        assertEquals(emptyList(), members("zed"))
    }

    @Test
    fun `an erased member is never returned although Discord still lists the name`() = testApplication {
        serve()
        subject(1001)
        subject(1003)
        directory.members = listOf(DirectoryMember(1001, "Alice", AVATAR), DirectoryMember(1003, "Alicia", AVATAR))
        runBlocking { fixtures.database.transaction { exec("UPDATE subjects SET discord_user_id = NULL WHERE discord_user_id = 1001") } }

        assertEquals(listOf("1003"), members("ali").ids())
        assertEquals(emptyList(), members("1001").ids())
    }

    @Test
    fun `the newest activity of a ticket or an audit entry comes first and members without any come last`() = testApplication {
        serve()
        ticketActivity(2001, "2020-01-01T00:00:00Z")
        ticketActivity(2003, "2021-01-01T00:00:00Z")
        subject(2002)
        subject(2004)
        auditActivity(2004)
        directory.members = listOf(2001L, 2002L, 2003L, 2004L).map { DirectoryMember(it, "Bob$it", AVATAR) }

        val found = members("bob")

        assertEquals(listOf("2004", "2003", "2001", "2002"), found.ids())
        assertEquals("2021-01-01T00:00:00Z", found[1].getValue("lastActivityAt").jsonPrimitive.content)
        assertEquals(JsonNull, found[3].getValue("lastActivityAt"))
    }

    @Test
    fun `eleven matches answer the ten newest by id when none has activity`() = testApplication {
        serve()
        val all = (5_000_000_001L..5_000_000_011L).toList()
        all.forEach(::subject)
        directory.members = all.map { DirectoryMember(it, "Ten$it", AVATAR) }

        assertEquals(all.reversed().take(10).map(Long::toString), members("ten").ids())
        assertEquals(all.reversed().take(10).map(Long::toString), members("5000000").ids())
    }

    @Test
    fun `a Discord failure on a name query is 503 and on a digit query the ids still answer`() = testApplication {
        serve()
        subject(7001001)
        directory.down = true

        val name = call(HttpMethod.Post, SEARCH, """{"query":"alice"}""")
        val digits = members("70010")

        assertEquals(HttpStatusCode.ServiceUnavailable, name.status)
        assertTrue(name.bodyAsText().contains("discord_unavailable"))
        assertEquals(listOf("7001001"), digits.ids())
        assertEquals(listOf("id"), staffTrail.of(StaffAuditAction.MEMBER_SEARCH).map { it.detail })
    }

    @Test
    fun `the read is recorded with the kinds of match only, never the query`() = testApplication {
        serve()
        subject(1001)
        directory.members = listOf(DirectoryMember(1001, "Alice", AVATAR))

        members("alice")
        members("100")

        val details = staffTrail.of(StaffAuditAction.MEMBER_SEARCH)
        assertEquals(listOf("name", "name,id"), details.map { it.detail })
        assertEquals(STAFF, details.first().actorId)
        for (event in staffTrail.events) {
            assertFalse(event.toString().contains("alice", ignoreCase = true), event.toString())
            assertFalse(event.path.contains("alice", ignoreCase = true))
        }
    }

    @Test
    fun `a staff read of a member is not activity`() = testApplication {
        serve()
        ticketActivity(3001, "2020-01-01T00:00:00Z")
        subject(3002)
        runBlocking {
            fixtures.audited.write(Actor.Staff(OTHER_STAFF), fixtures.reason) { scope ->
                scope.record(AuditAction("staff.user_lookup"), AuditTarget(AuditTargetKind.ACCESS, 0L), null, null, 3002L)
            }
        }
        directory.members = listOf(3001L, 3002L).map { DirectoryMember(it, "Cyn$it", AVATAR) }

        val found = members("cyn")

        assertEquals(listOf("3001", "3002"), found.ids())
        assertEquals("2020-01-01T00:00:00Z", found[0].getValue("lastActivityAt").jsonPrimitive.content)
        assertEquals(JsonNull, found[1].getValue("lastActivityAt"))
    }

    @Test
    fun `the most active member comes first among more than two hundred matches`() = testApplication {
        serve()
        val all = (6_000_000_001L..6_000_000_250L).toList()
        all.forEach(::subject)
        ticketActivity(6_000_000_250L, "2022-01-01T00:00:00Z")
        directory.members = all.map { DirectoryMember(it, "Many$it", AVATAR) }

        assertEquals("6000000250", members("6000000").ids().first())
    }

    private companion object {
        const val AVATAR = "https://cdn.example/a.png"
        const val ROLE = 10L
        const val OTHER_STAFF = 6000L
        const val SEARCH = "/api/v1/admin/users/search"
    }
}
