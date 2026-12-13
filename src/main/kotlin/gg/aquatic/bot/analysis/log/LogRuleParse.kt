package gg.aquatic.bot.analysis.log

/** Outcome of reading one rule; an invalid one names its file, the rule id when it had a usable one, and what it broke. */
sealed interface LogRuleParse {
    data class Valid(val rule: LogRule) : LogRuleParse

    data class Invalid(val file: String, val ruleId: String?, val reason: String) : LogRuleParse
}
