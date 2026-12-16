package gg.aquatic.bot.analysis.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The format-1 Waves export is a restricted vocabulary. Reject unfamiliar constraints rather than silently ignoring them. */
internal class WavesSchema(val root: JsonObject) {
    private val definitions = root["\$defs"]?.jsonObject.orEmpty()

    init {
        require(root["\$schema"] == JsonPrimitive("https://json-schema.org/draft/2020-12/schema"))
        require(root.keys.any { it in setOf("type", "oneOf", "anyOf", "\$ref") })
        checkNode(root, 0)
    }

    fun reference(node: JsonObject): JsonObject? = node["\$ref"]?.let {
        val link = it.jsonPrimitive.content
        require(link.startsWith("#/\$defs/"))
        definitions.getValue(link.substringAfter("#/\$defs/")).jsonObject
    }

    fun types(node: JsonObject): List<String> = when (val type = node["type"]) {
        null -> emptyList()
        is JsonArray -> type.map { it.jsonPrimitive.content }
        else -> listOf(type.jsonPrimitive.content)
    }

    fun matches(pattern: JsonElement, text: String): Boolean =
        patterns.getValue(pattern.jsonPrimitive.content).matches(text)

    private fun checkNode(node: JsonObject, depth: Int) {
        require(depth <= 64)
        for ((key, value) in node) {
            when (key) {
                "\$schema", "title", "description", "x-waves-kind", "x-waves-discriminator", "x-waves-key-kind" ->
                    require(value.jsonPrimitive.isString)
                "type" -> require(types(node).let { it.size in 1..TYPES.size && TYPES.containsAll(it) })
                "\$defs", "properties" -> value.jsonObject.values.forEach { checkNode(it.jsonObject, depth + 1) }
                "\$ref" -> reference(node)
                "enum" -> require(value.jsonArray.isNotEmpty() && value.jsonArray.all { it is JsonPrimitive })
                "const" -> require(value is JsonPrimitive)
                "pattern" -> require(value.jsonPrimitive.content in patterns)
                "minimum", "maximum" -> require(!value.jsonPrimitive.isString && value.jsonPrimitive.content.toBigDecimalOrNull() != null)
                "uniqueItems" -> require(value == JsonPrimitive(true))
                "unevaluatedProperties" -> require(value == JsonPrimitive(false))
                "required" -> {
                    val fields = node.getValue("properties").jsonObject
                    require(value.jsonArray.all { it.jsonPrimitive.isString && it.jsonPrimitive.content in fields })
                }
                "items", "propertyNames", "additionalProperties" -> checkNode(value.jsonObject, depth + 1)
                "anyOf" -> {
                    require(value.jsonArray.size == 2 && value.jsonArray[1].jsonObject == NULL_TYPE)
                    checkNode(value.jsonArray.first().jsonObject, depth + 1)
                }
                "allOf" -> {
                    val parts = value.jsonArray
                    require(parts.size == 2 && "\$ref" in parts.first().jsonObject && "properties" in parts.last().jsonObject)
                    parts.forEach { checkNode(it.jsonObject, depth + 1) }
                }
                "oneOf" -> {
                    require(value.jsonArray.isNotEmpty() && node["x-waves-discriminator"] == JsonPrimitive("type"))
                    value.jsonArray.forEach { checkNode(it.jsonObject, depth + 1) }
                }
                else -> throw IllegalArgumentException()
            }
        }
    }

    private companion object {
        val TYPES = setOf("integer", "number", "string", "boolean", "null", "array", "object")
        val NULL_TYPE = JsonObject(mapOf("type" to JsonPrimitive("null")))
        // Never compile a pattern supplied by a bundle. These are the two scalar grammars in SchemaJsonBuilder.
        val patterns = listOf(
            "^([-+]?[0-9]+|0x[0-9a-fA-F]+|0o[0-7]+)$",
            "^([-+]?(\\.[0-9]+|[0-9]+(\\.[0-9]*)?)([eE][-+]?[0-9]+)?|[-+]?\\.(inf|Inf|INF)|\\.(nan|NaN|NAN))$",
        ).associateWith(::Regex)
    }
}
