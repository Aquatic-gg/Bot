package gg.aquatic.bot.analysis.log

import gg.aquatic.bot.analysis.Severity

/** One known problem: a line [pattern] that identifies it, what it means and how to fix it. Ids are permanent once released. */
data class LogRule(
    val id: String,
    val pattern: Regex,
    val product: String,
    val severity: Severity,
    val explanation: String,
    val fix: String,
)
