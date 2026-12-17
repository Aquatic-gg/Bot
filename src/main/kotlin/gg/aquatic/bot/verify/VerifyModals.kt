package gg.aquatic.bot.verify

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.command.DurationInput
import gg.aquatic.bot.command.ModalHandler
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.marketplace.MarketplaceProviders
import gg.aquatic.bot.marketplace.PurchaseClaim
import gg.aquatic.bot.privacy.MemberOperations
import gg.aquatic.bot.verify.review.DecideResult
import gg.aquatic.bot.verify.review.ReviewService
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import java.time.Duration

/**
 * The verification forms: a member's claim, and staff's reason for a decision. Every field is client input: it is
 * bounded again here, and the staff permission is checked again, because a form can be submitted without its button.
 */
class VerifyModals(
    private val providers: MarketplaceProviders,
    private val service: VerifyService,
    private val reviews: ReviewService,
    private val operations: MemberOperations,
    private val available: suspend () -> Boolean,
) : ModalHandler {
    override val prefix: String = VerifyCustomId.PREFIX

    override suspend fun handle(event: ModalInteractionEvent, payload: String) {
        if (event.guild == null) {
            event.reply(VerifyText.NOT_IN_SERVER).setEphemeral(true).await()
            return
        }
        when (val action = VerifyCustomId.parse(event.modalId)) {
            is VerifyCustomId.Action.Voxel -> {
                val user = event.user.idLong
                val operation = operations.enter(user)
                if (operation == null) event.reply(VerifyText.TABLE_FULL).setEphemeral(true).await()
                else operation.use {
                    event.deferReply(true).await()
                    val code = event.getValue(ClaimModal.FIELD_PROOF)?.asString?.trim().orEmpty()
                    val text = if (available()) service.finishVoxel(checkNotNull(event.guild).idLong, user, action.nonce, code)
                    else VerifyText.NOT_AVAILABLE
                    event.hook.sendMessage(text).setEphemeral(true).setAllowedMentions(emptySet()).await()
                }
            }
            is VerifyCustomId.Action.Claim -> {
                val operation = operations.enter(event.user.idLong)
                if (operation == null) event.reply(VerifyText.TABLE_FULL).setEphemeral(true).await()
                else operation.use { claim(event, action) }
            }
            is VerifyCustomId.Action.Approve -> decide(event, action.reviewId, approve = true)
            is VerifyCustomId.Action.Deny -> decide(event, action.reviewId, approve = false)
            null -> event.reply(VerifyText.NOT_AVAILABLE).setEphemeral(true).await()
        }
    }

    private suspend fun claim(event: ModalInteractionEvent, action: VerifyCustomId.Action.Claim) {
        event.deferReply(true).await()
        val prompt = providers[action.marketplace]?.prompt
        val proof = event.getValue(ClaimModal.FIELD_PROOF)?.asString?.trim().orEmpty()
        val account = event.getValue(ClaimModal.FIELD_ACCOUNT)?.asString?.trim()?.takeIf { it.isNotEmpty() }
        val text = when {
            !available() || prompt == null -> VerifyText.NOT_AVAILABLE
            proof.isEmpty() || proof.length > prompt.proofMax -> VerifyText.NO_MATCH
            account != null && account.length > (prompt.accountMax ?: 0) -> VerifyText.NO_MATCH
            else -> service.claim(event.user.idLong, action.marketplace, PurchaseClaim(proof, account))
        }
        event.hook.sendMessage(text).setAllowedMentions(emptySet()).await()
    }

    private suspend fun decide(event: ModalInteractionEvent, reviewId: Long, approve: Boolean) {
        val isStaff = StaffGate.isStaff(event.member)
        event.deferReply(true).await()
        val reason = Reason.parse(event.getValue(DecisionModal.FIELD_REASON)?.asString.orEmpty().trim())
        val rawDuration = event.getValue(DecisionModal.FIELD_DURATION)?.asString?.trim().orEmpty()
        val duration: Duration? = if (approve && rawDuration.isNotEmpty()) DurationInput.parse(rawDuration) else null
        val text = when {
            reason == null -> VerifyText.BAD_REASON
            approve && rawDuration.isNotEmpty() && duration == null -> VerifyText.BAD_DURATION
            else -> describe(reviews.decide(event.user.idLong, isStaff, reviewId, approve, reason, duration))
        }
        event.hook.sendMessage(text).setAllowedMentions(emptySet()).await()
    }

    private fun describe(result: DecideResult): String = when (result) {
        is DecideResult.Approved -> VerifyText.approved(result.alreadyHeld)
        DecideResult.Denied -> VerifyText.DECISION_DENIED
        DecideResult.NotStaff -> VerifyText.NOT_STAFF
        DecideResult.SelfDecision -> VerifyText.OWN_REQUEST
        DecideResult.Missing -> VerifyText.MISSING_REVIEW
        DecideResult.AlreadyDecided -> VerifyText.ALREADY_DECIDED
        DecideResult.Blacklisted -> VerifyText.DECISION_BLACKLISTED
        DecideResult.ClaimedByOther -> VerifyText.DECISION_CLAIMED
        DecideResult.UnknownProduct -> VerifyText.DECISION_UNKNOWN_PRODUCT
    }
}
