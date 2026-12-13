package gg.aquatic.bot.analysis

/** One thing an [Analyzer] found: what it means and how to fix it, with the line that showed it when there is one. */
data class Finding(
    val ruleId: String?,
    val product: String?,
    val severity: Severity,
    val explanation: String,
    val fix: String,
    val evidence: String? = null,
)
