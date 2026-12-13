package gg.aquatic.bot.pings

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.command.SelectHandler
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent

/**
 * The ping menu submission. The values come from the client, so [PingRoles] checks them against the registry; the options the
 * menu carried are read from the message Discord holds, and a role the menu did not offer is never touched.
 */
class PingSelect(private val roles: PingRoles) : SelectHandler {
    override val prefix: String = "pings"

    override suspend fun handle(event: StringSelectInteractionEvent, payload: String) {
        if (payload != PICK) {
            event.reply("That menu is no longer available.").setEphemeral(true).await()
            return
        }
        event.deferEdit().await()
        val userId = event.user.idLong
        val outcome = roles.apply(userId, event.component.options.map { it.value }, event.values)
        event.hook.editOriginal(PingMenuView.edit(roles.menu(userId), PingMenuView.describe(outcome))).await()
    }

    private companion object {
        const val PICK = "pick"
    }
}
