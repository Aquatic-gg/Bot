package gg.aquatic.bot.assets.command

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.assets.AssetPolicy
import gg.aquatic.bot.assets.AssetStore
import gg.aquatic.bot.command.SelectHandler
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent
import java.time.Clock

/**
 * The asset menu of `/assets`. The chosen value comes from the client, so it is parsed as an id and the asset is read again
 * for the member; what they may do with it is decided now, not by the menu that offered it.
 */
class AssetSelect(
    private val assets: AssetStore,
    private val products: suspend () -> List<Product>,
    private val clock: Clock = Clock.systemUTC(),
) : SelectHandler {
    override val prefix: String = AssetButtons.PREFIX

    override suspend fun handle(event: StringSelectInteractionEvent, payload: String) {
        val assetId = event.values.singleOrNull()?.let(AssetButtons::assetId)
        if (payload != PICK || assetId == null) {
            event.reply(AssetText.GENERIC).setEphemeral(true).await()
            return
        }
        if (event.guild == null) {
            event.reply(AssetText.NOT_IN_SERVER).setEphemeral(true).await()
            return
        }
        event.deferReply(true).await()
        val candidate = assets.candidate(event.user.idLong, assetId)
        val decision = candidate?.decision(clock.instant())
        if (candidate == null || decision == null || decision == AssetPolicy.Decision.Hidden) {
            event.hook.sendMessage(AssetText.UNAVAILABLE).await()
            return
        }
        val asset = candidate.asset
        val name = products().firstOrNull { it.id == asset.productId }?.name.orEmpty()
        val reply = event.hook.sendMessage(AssetText.detail(asset, name, AssetText.marker(decision, asset))).setAllowedMentions(emptySet())
        when {
            decision == AssetPolicy.Decision.Downloadable -> reply.setComponents(ActionRow.of(Button.success(AssetButtons.downloadId(asset.id), "Download")))
            decision is AssetPolicy.Decision.Locked && decision.marketplace == Marketplace.BUILTBYBIT ->
                reply.setComponents(ActionRow.of(Button.primary(AssetButtons.checkId(asset.id), "Check my review")))
        }
        reply.await()
    }

    companion object {
        const val PICK = "pick"
    }
}
