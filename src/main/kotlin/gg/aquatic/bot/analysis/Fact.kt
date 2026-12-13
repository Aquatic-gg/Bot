package gg.aquatic.bot.analysis

/** A detected piece of context that is not a problem, such as the server software or a version. */
data class Fact(val label: String, val value: String)
