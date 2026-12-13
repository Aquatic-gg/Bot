package gg.aquatic.bot.punishment

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.discord.MemberModeration
import gg.aquatic.bot.discord.ModerationResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PunishmentServiceTest {
    private val store = mockk<PunishmentStore>()
    private val moderation = mockk<MemberModeration>()
    private val service = PunishmentService(store, moderation)
    private val staff = Actor.Staff(STAFF_ID)
    private val reason = checkNotNull(Reason.parse("because tests"))

    private val clear = PunishStanding(
        targetIsBot = false,
        targetInGuild = true,
        targetIsAdmin = false,
        targetIsStaff = false,
        invokerIsAdmin = false,
        invokerOutranks = true,
        botOutranks = true,
    )

    private fun punishment(type: PunishmentType) = Punishment(7, TARGET_ID, type, null, Instant.EPOCH, null, null, null)

    private fun mute(duration: Duration? = Duration.ofDays(1)) = PunishmentRequest(TARGET_ID, PunishmentType.MUTE, null, duration)

    @Test
    fun `each rule is checked in the order of the command and the first broken one is reported`() {
        val worst = clear.copy(
            targetIsBot = true,
            targetIsAdmin = true,
            targetIsStaff = true,
            targetInGuild = false,
            invokerOutranks = false,
            botOutranks = false,
        )
        val base = worst.copy(targetIsBot = false)
        val noRank = clear.copy(invokerOutranks = false, botOutranks = false)
        val cases = listOf(
            Case(PunishRefusal.BOT, TARGET_ID, mute(), worst),
            Case(PunishRefusal.SELF, STAFF_ID, mute(), base),
            Case(PunishRefusal.ADMINISTRATOR, TARGET_ID, mute(), base),
            Case(PunishRefusal.STAFF_NEEDS_ADMIN, TARGET_ID, mute(), base.copy(targetIsAdmin = false)),
            Case(PunishRefusal.MUTE_NEEDS_DURATION, TARGET_ID, mute(null), clear),
            Case(PunishRefusal.MUTE_TOO_LONG, TARGET_ID, mute(Duration.ofDays(28).plusSeconds(1)), clear),
            Case(PunishRefusal.MUTE_NOT_IN_GUILD, TARGET_ID, mute(), noRank.copy(targetInGuild = false)),
            Case(PunishRefusal.MUTE_INVOKER_RANK, TARGET_ID, mute(), noRank),
            Case(PunishRefusal.MUTE_BOT_RANK, TARGET_ID, mute(), clear.copy(botOutranks = false)),
        )
        for (case in cases) {
            assertEquals(case.expected, service.check(STAFF_ID, case.userId, case.request.type, case.request.duration, case.standing), case.expected.name)
        }
    }

    private data class Case(val expected: PunishRefusal, val userId: Long, val request: PunishmentRequest, val standing: PunishStanding)

    @Test
    fun `staff is protected from everyone but an administrator, and only a mute is held to the mute rules`() {
        val staffTarget = clear.copy(targetIsStaff = true)
        assertEquals(PunishRefusal.STAFF_NEEDS_ADMIN, service.check(STAFF_ID, TARGET_ID, PunishmentType.WARN, null, staffTarget))
        assertNull(service.check(STAFF_ID, TARGET_ID, PunishmentType.WARN, null, staffTarget.copy(invokerIsAdmin = true)))
        assertNull(service.check(STAFF_ID, TARGET_ID, PunishmentType.BLACKLIST, null, clear.copy(targetInGuild = false, botOutranks = false)))
        assertNull(service.check(STAFF_ID, TARGET_ID, PunishmentType.MUTE, Duration.ofDays(28), clear))
    }

    @Test
    fun `a refused punishment writes nothing and never reaches Discord`() = runTest {
        val outcome = service.punish(staff, reason, mute(null), clear)

        assertEquals(PunishmentService.Outcome.Refused(PunishRefusal.MUTE_NEEDS_DURATION), outcome)
        coVerify(exactly = 0) { store.create(any(), any(), any(), any()) }
        coVerify(exactly = 0) { moderation.timeout(any(), any(), any()) }
    }

    @Test
    fun `a mute is stored first and then the timeout is set`() = runTest {
        val created = PunishResult.Created(punishment(PunishmentType.MUTE), 0)
        coEvery { store.create(any(), any(), any(), any()) } returns created
        coEvery { moderation.timeout(any(), any(), any()) } returns ModerationResult.Applied

        val outcome = service.punish(staff, reason, mute(), clear)

        assertEquals(PunishmentService.Outcome.Stored(created, ModerationResult.Applied), outcome)
        coVerifyOrder {
            store.create(staff, reason, mute(), any())
            moderation.timeout(TARGET_ID, Duration.ofDays(1), "Staff mute, punishment #7")
        }
    }

    @Test
    fun `a timeout Discord refuses keeps the record and reports the refusal`() = runTest {
        val created = PunishResult.Created(punishment(PunishmentType.MUTE), 0)
        coEvery { store.create(any(), any(), any(), any()) } returns created
        coEvery { moderation.timeout(any(), any(), any()) } returns ModerationResult.Denied("no permission")

        val outcome = service.punish(staff, reason, mute(), clear)

        assertEquals(PunishmentService.Outcome.Stored(created, ModerationResult.Denied("no permission")), outcome)
    }

    @Test
    fun `a punishment other than a mute, or one the store did not create, never touches Discord`() = runTest {
        coEvery { store.create(any(), any(), any(), any()) } returns PunishResult.Created(punishment(PunishmentType.WARN), 0) andThen
            PunishResult.AlreadyActive(7)

        val warn = service.punish(staff, reason, PunishmentRequest(TARGET_ID, PunishmentType.WARN), clear)
        val repeated = service.punish(staff, reason, mute(), clear)

        assertNull((warn as PunishmentService.Outcome.Stored).discord)
        assertNull((repeated as PunishmentService.Outcome.Stored).discord)
        coVerify(exactly = 0) { moderation.timeout(any(), any(), any()) }
    }

    @Test
    fun `pardoning a mute lifts the timeout and pardoning another type does not`() = runTest {
        coEvery { store.pardon(staff, reason, 7) } returns PunishResult.Pardoned(punishment(PunishmentType.MUTE), 0)
        coEvery { store.pardon(staff, reason, 8) } returns PunishResult.Pardoned(punishment(PunishmentType.WARN), 0)
        coEvery { store.pardon(staff, reason, 9) } returns PunishResult.NotActive
        coEvery { moderation.clearTimeout(TARGET_ID, "Staff pardon, punishment #7") } returns ModerationResult.Applied

        assertEquals(ModerationResult.Applied, service.pardon(staff, reason, 7).discord)
        assertNull(service.pardon(staff, reason, 8).discord)
        assertTrue(service.pardon(staff, reason, 9).result is PunishResult.NotActive)
        coVerify(exactly = 1) { moderation.clearTimeout(any(), any()) }
    }

    private companion object {
        const val STAFF_ID = 111L
        const val TARGET_ID = 222L
    }
}
