package gg.aquatic.bot.reviews

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * The visible reviews of a scope. [count] includes unrated imports; [average] and [stars] cover only the [rated] ones, so an
 * unrated review never drags the average.
 */
data class ReviewAggregate(val count: Int, val rated: Int, val stars: Map<Int, Int>) {
    val average: BigDecimal? = if (rated == 0) null else
        BigDecimal(stars.entries.sumOf { it.key * it.value }).divide(BigDecimal(rated), AVERAGE_SCALE, RoundingMode.HALF_UP)

    private companion object {
        const val AVERAGE_SCALE = 2
    }
}
