package gg.aquatic.bot.verify

import gg.aquatic.bot.marketplace.ClaimPrompt
import gg.aquatic.bot.marketplace.MarketplaceProvider
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.verify.review.DecideResult
import gg.aquatic.bot.verify.review.ReviewService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.modals.ModalMapping
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import java.time.Duration
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VerifyModalsTest {
    private val provider = mockk<MarketplaceProvider> {
        every { marketplace } returns Marketplace.BUILTBYBIT
        every { prompt } returns ClaimPrompt("Buyer id", 10, "Transaction id", 20)
    }
    private val single = mockk<MarketplaceProvider> {
        every { marketplace } returns Marketplace.SPIGOTMC
        every { prompt } returns ClaimPrompt("Transaction", 10)
    }
    private val service = mockk<VerifyService>()
    private val reviews = mockk<ReviewService>()
    private val operations = MemberOperations()
    private val modals = VerifyModals(MarketplaceProviders(listOf(provider, single)), service, reviews, operations) { available }
    private val sent = slot<String>()
    private var available = true

    private fun event(id: String, fields: Map<String, String>, staff: Boolean = true): ModalInteractionEvent {
        val event = mockk<ModalInteractionEvent>()
        val reply = mockk<ReplyCallbackAction>()
        val hook = mockk<InteractionHook>()
        val action = mockk<WebhookMessageCreateAction<Message>>()
        every { event.guild } returns mockk<Guild>()
        every { event.modalId } returns id
        every { event.member } returns mockk<Member> { every { hasPermission(Permission.MANAGE_SERVER) } returns staff }
        every { event.user } returns mockk<User> { every { idLong } returns MEMBER }
        every { event.deferReply(true) } returns reply
        every { reply.submit() } returns CompletableFuture.completedFuture(hook)
        every { event.getValue(any<String>()) } answers { fields[firstArg()]?.let { value -> mockk<ModalMapping> { every { asString } returns value } } }
        every { event.hook } returns hook
        every { action.submit() } returns CompletableFuture.completedFuture<Message>(null)
        every { hook.sendMessage(capture(sent)) } returns action
        every { action.setAllowedMentions(any()) } returns action
        return event
    }

    private fun claimFields(proof: String, account: String? = null) =
        listOfNotNull(ClaimModal.FIELD_PROOF to proof, account?.let { ClaimModal.FIELD_ACCOUNT to it }).toMap()

    @Test
    fun `the claim is protected before its deferred acknowledgement returns`() = runTest {
        val submission = event("verify:claim:BUILTBYBIT", claimFields("7", "TX"))
        val ack = submission.deferReply(true)
        val pending = CompletableFuture<InteractionHook>()
        every { ack.submit() } returns pending
        val work = async(start = CoroutineStart.UNDISPATCHED) { modals.handle(submission, "") }
        assertNull(operations.beginErasure(MEMBER))
        work.cancelAndJoin()
        assertNotNull(operations.beginErasure(MEMBER)).close()
        coVerify(exactly = 0) { service.claim(any(), any(), any()) }
    }

    @Test
    fun `a claim field longer than its prompt allows, an empty proof or an account the prompt does not ask for never reaches the service`() = runTest {
        val refused = listOf(
            "verify:claim:BUILTBYBIT" to claimFields("1".repeat(11), "TX"),
            "verify:claim:BUILTBYBIT" to claimFields("7", "x".repeat(21)),
            "verify:claim:BUILTBYBIT" to claimFields("   ", "TX"),
            "verify:claim:SPIGOTMC" to claimFields("TX-1", "someone"),
            "verify:claim:SPIGOTMC" to claimFields("x".repeat(11)),
        )

        refused.forEach { (id, fields) ->
            modals.handle(event(id, fields), "")
            assertEquals(VerifyText.NO_MATCH, sent.captured, "$id $fields")
        }

        coVerify(exactly = 0) { service.claim(any(), any(), any()) }
    }

    @Test
    fun `a claim within its bounds is trimmed and handed to the service with the clicking member`() = runTest {
        coEvery { service.claim(MEMBER, Marketplace.BUILTBYBIT, PurchaseClaim("7", "TX-1")) } returns "linked"

        modals.handle(event("verify:claim:BUILTBYBIT", claimFields(" 7 ", " TX-1 ")), "")

        assertEquals("linked", sent.captured)
    }

    @Test
    fun `a claim while the review channel is unfit is answered as unavailable without a lookup`() = runTest {
        available = false

        modals.handle(event("verify:claim:BUILTBYBIT", claimFields("7", "TX-1")), "")

        assertEquals(VerifyText.NOT_AVAILABLE, sent.captured)
        coVerify(exactly = 0) { service.claim(any(), any(), any()) }
    }

    @Test
    fun `an approval with a reason and a duration reaches the service as the staff member, a denial ignores any duration`() = runTest {
        coEvery { reviews.decide(MEMBER, true, 5L, true, any(), match { it == Duration.ofDays(30) }) } returns DecideResult.Approved(9L, alreadyHeld = false)
        coEvery { reviews.decide(MEMBER, true, 6L, false, any(), null) } returns DecideResult.Denied

        modals.handle(event("verify:approve:5", mapOf(DecisionModal.FIELD_REASON to "proof checked", DecisionModal.FIELD_DURATION to "30d")), "")
        assertEquals(VerifyText.approved(alreadyHeld = false), sent.captured)

        modals.handle(event("verify:deny:6", mapOf(DecisionModal.FIELD_REASON to "unreadable", DecisionModal.FIELD_DURATION to "30d")), "")
        assertEquals(VerifyText.DECISION_DENIED, sent.captured)
    }

    @Test
    fun `a reason outside its bounds or a duration that cannot be read is answered without a decision`() = runTest {
        modals.handle(event("verify:deny:6", mapOf(DecisionModal.FIELD_REASON to "no")), "")
        assertEquals(VerifyText.BAD_REASON, sent.captured)

        modals.handle(event("verify:deny:6", mapOf(DecisionModal.FIELD_REASON to "x".repeat(501))), "")
        assertEquals(VerifyText.BAD_REASON, sent.captured)

        modals.handle(event("verify:approve:5", mapOf(DecisionModal.FIELD_REASON to "proof checked", DecisionModal.FIELD_DURATION to "soon")), "")
        assertEquals(VerifyText.BAD_DURATION, sent.captured)

        coVerify(exactly = 0) { reviews.decide(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a decision form submitted without the staff permission is passed on as not staff and answered as refused`() = runTest {
        coEvery { reviews.decide(MEMBER, false, 5L, true, any(), null) } returns DecideResult.NotStaff

        modals.handle(event("verify:approve:5", mapOf(DecisionModal.FIELD_REASON to "proof checked"), staff = false), "")

        assertEquals(VerifyText.NOT_STAFF, sent.captured)
    }

    private companion object {
        const val MEMBER = 77L
    }
}
