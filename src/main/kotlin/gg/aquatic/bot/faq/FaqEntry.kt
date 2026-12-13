package gg.aquatic.bot.faq

/**
 * One FAQ entry. [id] is the file name stem and is permanent: never renamed or reused, because other features
 * (the analyzer) refer to entries by it. [product] is a product slug or [GENERAL].
 */
data class FaqEntry(
    val id: String,
    val product: String,
    val question: String,
    val answer: String,
) {
    companion object {
        const val GENERAL = "general"
    }
}
