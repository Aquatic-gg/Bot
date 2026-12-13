package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.write.WriteBody
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import io.ktor.server.application.ApplicationCall

/** Reads and checks the path parameters of the staff routes; a bad one throws [WriteBody.Invalid] naming the parameter. */
internal object PathParams {
    private const val MAX_ID_DIGITS = 19

    /** A positive Discord or row id: digits only, so no sign, space, exponent or overflow gets to the services. */
    fun id(call: ApplicationCall, name: String): Long {
        val raw = call.parameters[name].orEmpty()
        if (raw.length !in 1..MAX_ID_DIGITS || !raw.all { it in '0'..'9' }) throw WriteBody.Invalid(ApiError.INVALID_FIELD, name)
        return raw.toLongOrNull()?.takeIf { it > 0 } ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, name)
    }

    fun slug(call: ApplicationCall, name: String): String = when (val checked = ProductRules.slug(call.parameters[name].orEmpty())) {
        is Validation.Valid -> checked.value
        is Validation.Invalid -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, name)
    }
}
