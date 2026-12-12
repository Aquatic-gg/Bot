package gg.aquatic.bot.product

import net.dv8tion.jda.api.utils.MarkdownSanitizer

/** Renders the admin list as one Discord message of at most [MAX_LENGTH] characters; products that do not fit are counted. */
internal object ProductListFormatter {
    const val MAX_LENGTH = 2000
    private const val MAX_LINE = 250
    private const val FOOTER_RESERVE = 40

    fun format(products: List<Product>): String {
        if (products.isEmpty()) return "No products."
        val lines = products.map(::line)
        if (lines.sumOf { it.length + 1 } - 1 <= MAX_LENGTH) return lines.joinToString("\n")

        var used = 0
        var kept = 0
        for (line in lines) {
            if (used + line.length + 1 > MAX_LENGTH - FOOTER_RESERVE) break
            used += line.length + 1
            kept++
        }
        val hidden = lines.size - kept
        val footer = if (hidden == 1) "1 more product not shown" else "$hidden more products not shown"
        return (lines.take(kept) + footer).joinToString("\n")
    }

    private fun line(product: Product): String {
        val parts = buildList {
            add("`${product.slug}` ${MarkdownSanitizer.escape(product.name)}")
            if (product.status == ProductStatus.ARCHIVED) add("archived")
            product.discordRoleId?.let { add("role <@&$it>") }
            product.ticketCategoryId?.let { add("category <#$it>") }
            if (product.listings.isNotEmpty()) add(product.listings.joinToString(",") { it.marketplace.name.lowercase() })
        }
        val text = parts.joinToString(" | ")
        return if (text.length <= MAX_LINE) text else text.take(MAX_LINE - 1) + "…"
    }
}
