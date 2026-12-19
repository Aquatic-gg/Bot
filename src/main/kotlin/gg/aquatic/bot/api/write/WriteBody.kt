package gg.aquatic.bot.api.write

import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.product.Change
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * A strictly read JSON request body: an object, only the fields the route knows, each of the type it expects.
 * Every problem is an [Invalid] that carries the API error to answer with.
 */
class WriteBody private constructor(private val fields: JsonObject) {
    class Invalid(val error: ApiError, val field: String? = null) : RuntimeException(error.code, null, false, false)

    /** The mandatory staff-given reason of every write. */
    fun reason(): Reason = Reason.parse(string(REASON)) ?: throw Invalid(ApiError.INVALID_FIELD, REASON)

    fun string(name: String): String = fields[name]?.let { stringOf(name, it) } ?: throw Invalid(ApiError.INVALID_FIELD, name)

    /** Null when the field is missing; a JSON `null` is refused because the field cannot be cleared. */
    fun optionalString(name: String): String? = fields[name]?.let { stringOf(name, it) }

    /** A missing field keeps the value, `null` clears it, a string sets it. */
    fun change(name: String): Change<String> = when (val value = fields[name]) {
        null -> Change.Keep
        JsonNull -> Change.To(null)
        else -> Change.To(stringOf(name, value))
    }

    fun int(name: String): Int {
        val value = fields[name] as? JsonPrimitive
        if (value == null || value.isString) throw Invalid(ApiError.INVALID_FIELD, name)
        return value.intOrNull ?: throw Invalid(ApiError.INVALID_FIELD, name)
    }

    /** Null when the field is missing; a string, a fraction or a JSON `null` is refused. */
    fun optionalInt(name: String): Int? = if (fields.containsKey(name)) int(name) else null

    /** A whole number that may not fit an Int; a string, a fraction or a JSON `null` is refused. */
    fun long(name: String): Long {
        val value = fields[name] as? JsonPrimitive
        if (value == null || value.isString) throw Invalid(ApiError.INVALID_FIELD, name)
        return value.longOrNull ?: throw Invalid(ApiError.INVALID_FIELD, name)
    }

    /** Null when the field is missing; anything but `true` or `false` is refused. */
    fun optionalBoolean(name: String): Boolean? {
        val value = fields[name] ?: return null
        val primitive = value as? JsonPrimitive
        if (primitive == null || primitive.isString) throw Invalid(ApiError.INVALID_FIELD, name)
        return primitive.booleanOrNull ?: throw Invalid(ApiError.INVALID_FIELD, name)
    }

    private fun stringOf(name: String, element: JsonElement): String {
        val primitive = element as? JsonPrimitive
        if (primitive == null || primitive is JsonNull || !primitive.isString) throw Invalid(ApiError.INVALID_FIELD, name)
        return primitive.content
    }

    companion object {
        const val REASON = "reason"
        private const val MAX_REPORTED_FIELD = 64

        /** [allowed] excludes [REASON], which every body may carry unless [reasonAllowed] is false (a read takes none). */
        fun parse(bytes: ByteArray, allowed: Set<String>, reasonAllowed: Boolean = true): WriteBody {
            val root = root(bytes)
            root.keys.firstOrNull { (it != REASON || !reasonAllowed) && it !in allowed }?.let {
                throw Invalid(ApiError.INVALID_FIELD, it.take(MAX_REPORTED_FIELD))
            }
            return WriteBody(root)
        }

        /** The body as a JSON object, for a route that checks its fields itself; anything else is [ApiError.BAD_REQUEST]. */
        fun root(bytes: ByteArray): JsonObject = try {
            Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: SerializationException) {
            throw Invalid(ApiError.BAD_REQUEST)
        } catch (_: CharacterCodingException) {
            throw Invalid(ApiError.BAD_REQUEST)
        } as? JsonObject ?: throw Invalid(ApiError.BAD_REQUEST)
    }
}
