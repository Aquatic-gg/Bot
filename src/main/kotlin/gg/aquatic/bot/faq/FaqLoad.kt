package gg.aquatic.bot.faq

/** A loaded catalog and the files that were skipped. */
data class FaqLoad(val catalog: FaqCatalog, val problems: List<FaqParse.Invalid>)
