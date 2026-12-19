package gg.aquatic.bot.assets.command

import dev.minn.jda.ktx.coroutines.await
import gg.aquatic.bot.assets.download.AssetDownloadService
import gg.aquatic.bot.assets.unlock.AssetUnlockService
import gg.aquatic.bot.assets.unlock.UnlockResult
import gg.aquatic.bot.command.ButtonHandler
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import java.time.Clock

/**
 * The Download and Check my review buttons, `assets:dl:<id>` and `assets:ck:<id>`. The id is the only thing the custom id
 * carries and it is parsed strictly; both services decide again from the stored state, so a forged or stale id gets the same
 * answer as no access. Replies are private to the member who clicked.
 */
class AssetButtons(
    private val unlock: AssetUnlockService,
    private val download: AssetDownloadService,
    private val clock: Clock = Clock.systemUTC(),
) : ButtonHandler {
    override val prefix: String = PREFIX

    override suspend fun handle(event: ButtonInteractionEvent, payload: String) {
        val request = parse(payload)
        if (request == null) {
            event.reply(AssetText.GENERIC).setEphemeral(true).await()
            return
        }
        if (event.guild == null) {
            event.reply(AssetText.NOT_IN_SERVER).setEphemeral(true).await()
            return
        }
        event.deferReply(true).await()
        val member = event.user.idLong
        if (request.download) {
            val text = AssetText.download(download.mint(member, request.assetId), clock.instant())
            event.hook.sendMessage(text).setAllowedMentions(emptySet()).await()
            return
        }
        val result = unlock.check(member, request.assetId)
        val reply = event.hook.sendMessage(AssetText.unlock(result)).setAllowedMentions(emptySet())
        if (result == UnlockResult.Unlocked) reply.setComponents(ActionRow.of(Button.success(downloadId(request.assetId), "Download")))
        reply.await()
    }

    internal data class Request(val download: Boolean, val assetId: Long)

    companion object {
        const val PREFIX = "assets"
        private const val DOWNLOAD = "dl"
        private const val CHECK = "ck"
        private const val MAX_DIGITS = 19

        fun downloadId(assetId: Long): String = "$PREFIX:$DOWNLOAD:$assetId"

        fun checkId(assetId: Long): String = "$PREFIX:$CHECK:$assetId"

        /** A positive id of at most 19 ASCII digits, nothing else; null for anything that is not exactly that. */
        fun assetId(text: String): Long? {
            if (text.isEmpty() || text.length > MAX_DIGITS || !text.all { it in '0'..'9' }) return null
            return text.toLongOrNull()?.takeIf { it > 0 }
        }

        internal fun parse(payload: String): Request? {
            val parts = payload.split(':')
            if (parts.size != 2) return null
            val id = assetId(parts[1]) ?: return null
            return when (parts[0]) {
                DOWNLOAD -> Request(true, id)
                CHECK -> Request(false, id)
                else -> null
            }
        }
    }
}
