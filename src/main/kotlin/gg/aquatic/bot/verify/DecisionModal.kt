package gg.aquatic.bot.verify

import net.dv8tion.jda.api.components.label.Label
import net.dv8tion.jda.api.components.textinput.TextInput
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.modals.Modal

/** What staff fill in after pressing Approve or Deny on a review card: the reason, and for an approval how long the license lasts. */
object DecisionModal {
    const val FIELD_REASON = "reason"
    const val FIELD_DURATION = "duration"
    const val MAX_DURATION = 8

    fun approve(reviewId: Long): Modal = Modal.create(VerifyCustomId.approve(reviewId), "Approve request #$reviewId")
        .addComponents(
            Label.of("Reason", reason()),
            Label.of("Duration such as 30d (empty: permanent)", TextInput.create(FIELD_DURATION, TextInputStyle.SHORT).setRequired(false).setMaxLength(MAX_DURATION).build()),
        )
        .build()

    fun deny(reviewId: Long): Modal = Modal.create(VerifyCustomId.deny(reviewId), "Deny request #$reviewId")
        .addComponents(Label.of("Reason (the member sees it)", reason()))
        .build()

    private fun reason(): TextInput = TextInput.create(FIELD_REASON, TextInputStyle.PARAGRAPH).setRequiredRange(MIN_REASON, MAX_REASON).build()

    private const val MIN_REASON = 3
    private const val MAX_REASON = 500
}
