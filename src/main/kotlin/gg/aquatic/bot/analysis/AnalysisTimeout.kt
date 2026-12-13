package gg.aquatic.bot.analysis

/** Thrown from inside a regex match when the [Deadline] has passed; carries no stack trace because it is control flow. */
class AnalysisTimeout : RuntimeException("analysis deadline passed", null, false, false)
