package gg.aquatic.bot.analysis

/** What an [Analyzer] made of one input; [partial] is true when it stopped early, so [findings] may be incomplete. */
data class AnalysisResult(
    val facts: List<Fact>,
    val findings: List<Finding>,
    val partial: Boolean = false,
)
