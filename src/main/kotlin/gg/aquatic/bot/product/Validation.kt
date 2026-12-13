package gg.aquatic.bot.product

/** Outcome of checking staff input; [Invalid.message] is safe to show to the staff member who typed it. */
sealed interface Validation<out T> {
    data class Valid<T>(val value: T) : Validation<T>

    data class Invalid(val message: String) : Validation<Nothing>
}

internal inline fun <T> Validation<T>.valueOr(onInvalid: (Validation.Invalid) -> Nothing): T = when (this) {
    is Validation.Valid -> value
    is Validation.Invalid -> onInvalid(this)
}
