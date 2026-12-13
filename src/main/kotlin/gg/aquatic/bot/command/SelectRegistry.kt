package gg.aquatic.bot.command

import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/** Routes select menu submissions to the [SelectHandler] of their custom-id prefix; an unknown menu or a failing handler answers the user privately. */
class SelectRegistry {
    private val logger = LoggerFactory.getLogger(SelectRegistry::class.java)
    private val handlers = ConcurrentHashMap<String, SelectHandler>()

    fun register(handler: SelectHandler) {
        require(PREFIX.matches(handler.prefix)) { "A select menu prefix must match ${PREFIX.pattern}: '${handler.prefix}'" }
        require(handlers.putIfAbsent(handler.prefix, handler) == null) { "Select menus '${handler.prefix}' are registered twice" }
    }

    suspend fun dispatch(event: StringSelectInteractionEvent) {
        val id = event.componentId
        val separator = id.indexOf(':')
        val handler = if (separator < 0) null else handlers[id.substring(0, separator)]
        if (handler == null) {
            logger.warn("No handler for a select menu with a custom id of {} characters", id.length)
            reply(event, "That menu is no longer available.")
            return
        }
        try {
            handler.handle(event, id.substring(separator + 1))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Select menu handler '{}' failed", handler.prefix, failure)
            reply(event, "Something went wrong handling that menu.")
        }
    }

    private fun reply(event: StringSelectInteractionEvent, message: String) {
        if (event.isAcknowledged) {
            event.hook.sendMessage(message).setEphemeral(true).queue()
        } else {
            event.reply(message).setEphemeral(true).queue()
        }
    }

    private companion object {
        val PREFIX = Regex("[a-z][a-z0-9-]{0,31}")
    }
}
