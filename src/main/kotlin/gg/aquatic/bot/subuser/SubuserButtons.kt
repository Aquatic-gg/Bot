package gg.aquatic.bot.subuser

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.ButtonHandler
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent

/**
 * The Accept and Decline buttons of an invitation. The custom id is untrusted: it is parsed strictly, and the service
 * answers only the member the invitation was sent to, whoever else holds the id.
 */
class SubuserButtons(private val service: SubuserService) : ButtonHandler {
    override val prefix: String = SubuserButtonIds.PREFIX

    override suspend fun handle(event: ButtonInteractionEvent, payload: String) {
        event.deferReply(true).await()
        val (action, grantId) = SubuserButtonIds.parse(payload) ?: run {
            event.hook.sendMessage(UNAVAILABLE).await()
            return
        }
        val clicker = event.user.idLong
        val answer = if (action == SubuserButtonIds.ACCEPT) service.accept(grantId, clicker) else service.decline(grantId, clicker)
        event.hook.sendMessage(text(answer)).await()
    }

    internal fun text(answer: InvitationAnswer): String = when (answer) {
        is InvitationAnswer.Accepted -> "You now share access to ${answer.productName}."
        is InvitationAnswer.Declined -> "You declined the invitation to ${answer.productName}."
        InvitationAnswer.Unavailable -> UNAVAILABLE
        InvitationAnswer.Expired -> "This invitation has expired. Ask the license holder to send a new one."
        InvitationAnswer.LicenseInactive -> "The license behind this invitation is no longer active."
        InvitationAnswer.LimitReached -> "The license holder has no free place left. Ask them to make room."
        InvitationAnswer.Blocked -> "You cannot accept this invitation."
    }

    private companion object {
        const val UNAVAILABLE = "This invitation is not available."
    }
}
