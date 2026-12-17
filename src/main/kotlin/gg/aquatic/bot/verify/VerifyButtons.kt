package gg.aquatic.bot.verify

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.ButtonHandler
import gg.aquatic.bot.command.StaffGate
import gg.aquatic.bot.privacy.MemberOperations
import net.dv8tion.jda.api.components.label.Label
import net.dv8tion.jda.api.components.textinput.TextInput
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.modals.Modal
import java.time.Clock

class VerifyButtons(private val operations: MemberOperations? = null, private val clock: Clock = Clock.systemUTC()) : ButtonHandler {
    override val prefix: String = VerifyCustomId.PREFIX

    override suspend fun handle(event: ButtonInteractionEvent, payload: String) {
        val action = VerifyCustomId.parse(event.componentId)
        if (action is VerifyCustomId.Action.Voxel) {
            val guild = event.guild?.idLong
            if (guild == null || operations?.voxel?.matches(action.nonce, guild, event.user.idLong, clock.instant()) != true) {
                event.reply(VerifyText.VOXEL_RETRY).setEphemeral(true).await()
                return
            }
            val code = TextInput.create(ClaimModal.FIELD_PROOF, TextInputStyle.SHORT).setRequiredRange(1, 512).build()
            val modal = Modal.create(event.componentId, "Verify Voxel.shop").addComponents(Label.of("Verification code", code)).build()
            event.replyModal(modal).await()
            return
        }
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
