package gg.aquatic.bot.pings

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.ButtonHandler
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent

/** The button under the showcase menu message; it opens the member's own ping menu, visible to them only. */
class PingButton(private val roles: PingRoles) : ButtonHandler {
    override val prefix: String = "pings"

    override suspend fun handle(event: ButtonInteractionEvent, payload: String) {
        if (payload != OPEN) {
            event.reply("That button is no longer available.").setEphemeral(true).await()
            return
        }
        event.deferReply(true).await()
        event.hook.sendMessage(PingMenuView.create(roles.menu(event.user.idLong))).await()
    }

    companion object {
        private const val OPEN = "open"
        const val OPEN_ID = "pings:$OPEN"
    }
}
