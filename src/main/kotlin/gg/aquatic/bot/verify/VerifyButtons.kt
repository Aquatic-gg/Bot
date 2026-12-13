package gg.aquatic.bot.verify

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.ButtonHandler
import gg.aquatic.bot.command.StaffGate
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent

/** Approve and Deny on a review card: staff only, and each opens the form for the reason, so a decision is never one stray click. */
class VerifyButtons : ButtonHandler {
    override val prefix: String = VerifyCustomId.PREFIX

    override suspend fun handle(event: ButtonInteractionEvent, payload: String) {
        val action = VerifyCustomId.parse(event.componentId)
        if (event.guild == null || action !is VerifyCustomId.Action.Approve && action !is VerifyCustomId.Action.Deny) {
            event.reply(VerifyText.NOT_AVAILABLE).setEphemeral(true).await()
            return
        }
        if (!StaffGate.isStaff(event.member)) {
            event.reply(VerifyText.NOT_STAFF).setEphemeral(true).await()
            return
        }
        val modal = when (action) {
            is VerifyCustomId.Action.Approve -> DecisionModal.approve(action.reviewId)
            is VerifyCustomId.Action.Deny -> DecisionModal.deny(action.reviewId)
            else -> return
        }
        event.replyModal(modal).await()
    }
}
