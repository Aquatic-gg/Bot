package gg.aquatic.bot.support

import dev.minn.jda.ktx.coroutines.await
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel

internal object HintMessage {
    suspend fun send(thread: ThreadChannel, text: String) {
        if (thread.isArchived || thread.isLocked) return
        thread.sendMessageComponents(TextDisplay.of(text))
            .useComponentsV2()
            .setAllowedMentions(emptyList())
            .await()
    }
}
