package gg.aquatic.bot.command

import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/** Routes button clicks to the [ButtonHandler] of their custom-id prefix; an unknown button or a failing handler answers the user privately. */
class ButtonRegistry {
    private val logger = LoggerFactory.getLogger(ButtonRegistry::class.java)
    private val handlers = ConcurrentHashMap<String, ButtonHandler>()

    fun register(handler: ButtonHandler) {
        require(PREFIX.matches(handler.prefix)) { "A button prefix must match ${PREFIX.pattern}: '${handler.prefix}'" }
        require(handlers.putIfAbsent(handler.prefix, handler) == null) { "Buttons '${handler.prefix}' are registered twice" }
    }

    suspend fun dispatch(event: ButtonInteractionEvent) {
        val id = event.componentId
        val separator = id.indexOf(':')
        val handler = if (separator < 0) null else handlers[id.substring(0, separator)]
        if (handler == null) {
            logger.warn("No handler for a button with a custom id of {} characters", id.length)
            reply(event, "That button is no longer available.")
            return
        }
        try {
            handler.handle(event, id.substring(separator + 1))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Button handler '{}' failed", handler.prefix, failure)
            reply(event, "Something went wrong handling that button.")
        }
    }

    private fun reply(event: ButtonInteractionEvent, message: String) {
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
