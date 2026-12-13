package gg.aquatic.bot.audit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Flat before or after state of a change, stored as a JSON object with sorted keys so equal states give equal text. */
@JvmInline
value class Snapshot(val values: Map<String, String?>) {
    fun toJson(): String =
        JsonObject(values.entries.sortedBy { it.key }.associate { (key, value) -> key to JsonPrimitive(value) }).toString()

    companion object {
        fun fromJson(text: String): Snapshot =
            Snapshot(Json.parseToJsonElement(text).jsonObject.mapValues { (_, element) ->
                if (element is JsonNull) null else (element as JsonPrimitive).content
            })
    }
}
