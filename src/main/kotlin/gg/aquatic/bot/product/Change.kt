package gg.aquatic.bot.product

/** One optional field of a patch: left alone, or set to a value (null clears it). */
sealed interface Change<out T> {
    data object Keep : Change<Nothing>

    data class To<T>(val value: T?) : Change<T>
}
