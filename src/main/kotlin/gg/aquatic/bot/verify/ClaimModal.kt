package gg.aquatic.bot.verify

import gg.aquatic.bot.marketplace.ClaimPrompt
import gg.aquatic.bot.product.Marketplace
import net.dv8tion.jda.api.components.label.Label
import net.dv8tion.jda.api.components.textinput.TextInput
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.modals.Modal

/** The claim form of one marketplace, built from the [ClaimPrompt] its provider supplies: one proof field and, when the prompt names one, an account field. */
object ClaimModal {
    const val FIELD_PROOF = "proof"
    const val FIELD_ACCOUNT = "account"

    fun build(marketplace: Marketplace, prompt: ClaimPrompt): Modal {
        val fields = buildList {
            add(Label.of(prompt.proofLabel, field(FIELD_PROOF, prompt.proofMax)))
            val accountLabel = prompt.accountLabel
            val accountMax = prompt.accountMax
            if (accountLabel != null && accountMax != null) add(Label.of(accountLabel, field(FIELD_ACCOUNT, accountMax)))
        }
        return Modal.create(VerifyCustomId.claim(marketplace), VerifyText.modalTitle(marketplace)).addComponents(fields).build()
    }

    private fun field(id: String, max: Int): TextInput = TextInput.create(id, TextInputStyle.SHORT).setRequiredRange(1, max).setRequired(true).build()
}
