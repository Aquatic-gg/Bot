package gg.aquatic.bot.marketplace

/**
 * What `/verify` asks a member for on one marketplace: a [proofLabel] field and, when the marketplace needs a second
 * factor, an [accountLabel] field. The maxima bound the text the command accepts before a provider reads it.
 */
data class ClaimPrompt(
    val proofLabel: String,
    val proofMax: Int,
    val accountLabel: String? = null,
    val accountMax: Int? = null,
) {
    init {
        require(proofLabel.isNotBlank() && proofMax in 1..MAX_FIELD) { "The proof field needs a label and a length of 1 to $MAX_FIELD" }
        require((accountLabel == null) == (accountMax == null)) { "The account field needs both a label and a length, or neither" }
        require(accountLabel == null || accountLabel.isNotBlank()) { "The account field needs a label" }
        require(accountMax == null || accountMax in 1..MAX_FIELD) { "The account field needs a length of 1 to $MAX_FIELD" }
    }

    companion object {
        const val MAX_FIELD = 100
    }
}
