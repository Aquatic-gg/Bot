package gg.aquatic.bot.stats.source

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.charset.CharacterCodingException
import kotlin.math.roundToInt

/**
 * Defensive reads of a provider's JSON. The body is untrusted: a field that is absent, of another type or outside its
 * range reads as null (or empty), never as an exception or an unchecked value.
 */
object JsonFields {
    const val MAX_COUNT = 1_000_000_000
    const val MAX_MC_VERSIONS = 30
    private const val MAX_RATING = 5.0
    private val VERSION = Regex("[0-9A-Za-z.+_-]{1,64}")
    private val MC_VERSION = Regex("[0-9][0-9.x]{0,15}")

    fun parse(body: ByteArray): JsonElement? = try {
        Json.parseToJsonElement(body.decodeToString(throwOnInvalidSequence = true))
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: CharacterCodingException) {
        null
    }

    /** The member at [path] of nested objects, or null as soon as a step is missing or not an object. */
    fun member(element: JsonElement?, vararg path: String): JsonElement? =
        path.fold(element) { current, name -> (current as? JsonObject)?.get(name) }

    fun array(element: JsonElement?): List<JsonElement>? = (element as? JsonArray)?.toList()

    fun version(element: JsonElement?): String? =
        text(element)?.trim()?.takeIf { VERSION.matches(it) }

    /** A rating from 0 to 5 rounded to two decimals; NaN, infinity, strings and out-of-range numbers read as null. */
    fun rating(element: JsonElement?): Double? {
        val value = number(element) ?: return null
        if (!value.isFinite() || value < 0.0 || value > MAX_RATING) return null
        return (value * 100).roundToInt() / 100.0
    }

    /** A whole count from 0 to [MAX_COUNT]; a fraction, a string or a number outside the range reads as null. */
    fun count(element: JsonElement?): Int? {
        val value = number(element) ?: return null
        if (!value.isFinite() || value < 0.0 || value > MAX_COUNT || value != Math.floor(value)) return null
        return value.toInt()
    }

    /** The well-formed game versions of a string array, in order, without repeats, at most [MAX_MC_VERSIONS]. */
    fun mcVersions(element: JsonElement?): List<String> =
        array(element).orEmpty()
            .mapNotNull { text(it)?.trim()?.takeIf { version -> MC_VERSION.matches(version) } }
            .distinct()
            .take(MAX_MC_VERSIONS)

    private fun text(element: JsonElement?): String? =
        (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun number(element: JsonElement?): Double? =
        (element as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
}
