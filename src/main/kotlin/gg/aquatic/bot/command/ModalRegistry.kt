package gg.aquatic.bot.command

import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/** Routes modal submissions to the [ModalHandler] of their custom-id prefix; an unknown modal or a failing handler answers the user privately. */
class ModalRegistry {
    private val logger = LoggerFactory.getLogger(ModalRegistry::class.java)
    private val handlers = ConcurrentHashMap<String, ModalHandler>()

    fun register(handler: ModalHandler) {
        require(PREFIX.matches(handler.prefix)) { "A modal prefix must match ${PREFIX.pattern}: '${handler.prefix}'" }
        require(handlers.putIfAbsent(handler.prefix, handler) == null) { "Modals '${handler.prefix}' are registered twice" }
    }

    suspend fun dispatch(event: ModalInteractionEvent) {
        val id = event.modalId
        val separator = id.indexOf(':')
        val handler = if (separator < 0) null else handlers[id.substring(0, separator)]
        if (handler == null) {
            logger.warn("No handler for a modal with a custom id of {} characters", id.length)
            reply(event, "That form is no longer available.")
            return
        }
        try {
            handler.handle(event, id.substring(separator + 1))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            logger.error("Modal handler '{}' failed", handler.prefix, failure)
            reply(event, "Something went wrong handling that form.")
        }
    }

    private fun reply(event: ModalInteractionEvent, message: String) {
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
