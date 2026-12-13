package gg.aquatic.bot.analysis.log

/** A loaded catalog and the files or rules that were skipped. */
data class LogRuleLoad(val catalog: LogRuleCatalog, val problems: List<LogRuleParse.Invalid>)
