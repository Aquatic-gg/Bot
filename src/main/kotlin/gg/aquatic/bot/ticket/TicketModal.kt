package gg.aquatic.bot.ticket

import gg.aquatic.bot.product.Product
import net.dv8tion.jda.api.components.label.Label
import net.dv8tion.jda.api.components.selections.SelectOption
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import net.dv8tion.jda.api.components.textinput.TextInput
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.modals.Modal

/** The opening modal: Discord allows five components, so the product choice and the four details fill it exactly. */
object TicketModal {
    const val TITLE = "Open a support ticket"

    /** Null when no product is active: a select menu cannot be empty and there is nothing to open a ticket about. */
    fun build(customId: String, products: List<Product>): Modal? {
        val offered = TicketForm.choices(products)
        if (offered.isEmpty()) return null
        val product = if (offered.size <= TicketForm.MAX_SELECT_OPTIONS) {
            val select = StringSelectMenu.create(TicketForm.FIELD_PRODUCT)
                .addOptions(offered.map { SelectOption.of(it.name.take(SelectOption.LABEL_MAX_LENGTH), it.id.toString()) })
                .build()
            Label.of("Product", select)
        } else {
            Label.of("Product slug", text(TicketForm.FIELD_PRODUCT, TextInputStyle.SHORT, 1, SLUG_LENGTH, required = true))
        }
        return Modal.create(customId, TITLE)
            .addComponents(
                product,
                Label.of("Minecraft version", text(TicketForm.FIELD_MC_VERSION, TextInputStyle.SHORT, 1, TicketForm.MAX_MC_VERSION, required = true)),
                Label.of("Server software", text(TicketForm.FIELD_SOFTWARE, TextInputStyle.SHORT, 1, TicketForm.MAX_SOFTWARE, required = true)),
                Label.of("Plugin version", text(TicketForm.FIELD_PLUGIN_VERSION, TextInputStyle.SHORT, 1, TicketForm.MAX_PLUGIN_VERSION, required = true)),
                Label.of("Log link (optional)", text(TicketForm.FIELD_LOG_LINK, TextInputStyle.SHORT, 1, TicketForm.MAX_LOG_LINK, required = false)),
            )
            .build()
    }

    private fun text(id: String, style: TextInputStyle, min: Int, max: Int, required: Boolean): TextInput =
        TextInput.create(id, style).setRequiredRange(min, max).setRequired(required).build()

    private const val SLUG_LENGTH = 32
}
