package gg.aquatic.bot.lookup

/** One page of a staff list; [next] is what the caller sends back to read the page after this one, null on the last page. */
data class Page<T>(val rows: List<T>, val next: String?)
