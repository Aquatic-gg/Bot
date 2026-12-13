package gg.aquatic.bot.faq

/** Outcome of reading one FAQ file; an invalid one names its file and the rule it broke. */
sealed interface FaqParse {
    data class Valid(val entry: FaqEntry) : FaqParse

    data class Invalid(val file: String, val reason: String) : FaqParse
}
