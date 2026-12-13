package gg.aquatic.bot.product

sealed interface ProductResult<out T> {
    data class Ok<T>(val value: T) : ProductResult<T>

    data class Rejected(val error: ProductError) : ProductResult<Nothing>
}
