package gg.aquatic.bot.punishment

import gg.aquatic.bot.product.Marketplace

/** A payment on a marketplace, as staff or the marketplace sync name it. */
data class PaymentRef(val marketplace: Marketplace, val reference: String) {
    init {
        require(FORMAT.matches(reference)) { "A payment reference must match ${FORMAT.pattern}" }
    }

    companion object {
        private val FORMAT = Regex("^[A-Za-z0-9_-]{1,64}$")

        /** The payment [raw] names, or null when it is not 1 to 64 letters, digits, `_` or `-`. */
        fun parse(marketplace: Marketplace, raw: String): PaymentRef? =
            if (FORMAT.matches(raw)) PaymentRef(marketplace, raw) else null
    }
}
