package gg.aquatic.bot.analysis.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Follow the selected discriminator only. Recursive definitions and wide maps share the same work budget. */
internal class ConfigCheck(private val schema: WavesSchema) {
    private var budget = 100_000
    private var warning: String? = null

    fun reply(input: JsonElement): String {
        val problem = check(schema.root, input, "$", 0)
        return problem ?: warning ?: "This YAML matches the config schema for that version."
    }

    private fun spend(cost: Int) {
        budget -= cost
        require(budget >= 0)
    }

    private fun check(original: JsonObject, input: JsonElement, path: String, depth: Int): String? {
        spend(1)
        require(depth <= 96)
        val nullable = original["anyOf"]?.jsonArray
        if (nullable != null && input == JsonNull) return null
        val node = nullable?.first()?.jsonObject ?: original
        val branches = node["oneOf"]?.jsonArray
        if (branches != null) {
            val key = node.getValue("x-waves-discriminator").jsonPrimitive.content
            val choice = input as? JsonObject ?: return "`$path` expects a section with a `${safe(key)}` choice."
            spend(branches.size)
            val choices = branches.associate { branch ->
                val body = branch.jsonObject
                val tag = body["allOf"]?.jsonArray?.last()?.jsonObject ?: body
                tag.getValue("properties").jsonObject.getValue(key).jsonObject.getValue("const") to body
            }
            require(choices.size == branches.size)
            val selected = choices[choice[key]] ?: return options(child(path, key), choices.keys)
            return check(selected, input, path, depth + 1)
        }

        val fields = node["allOf"]?.jsonArray?.map { it.jsonObject }?.plus(node) ?: listOf(node)
        spend(fields.size)
        val parts = fields.map { schema.reference(it) ?: it }
        require(parts.none { "\$ref" in it })
        for (part in parts) {
            if ("oneOf" in part) return check(part, input, path, depth + 1)
            val mismatch = mismatch(part, input, path)
            if (mismatch != null) return mismatch
        }
        return when (input) {
            is JsonObject -> section(parts, node["unevaluatedProperties"] == JsonPrimitive(false), input, path, depth)
            is JsonArray -> list(parts.first(), input, path, depth)
            else -> null
        }
    }

    private fun mismatch(node: JsonObject, input: JsonElement, path: String): String? {
        val types = schema.types(node)
        if (types.isNotEmpty() && types.none { conforms(it, input) }) {
            return "`$path` expects ${expected(types)}. Change the value to that type."
        }
        node["const"]?.let { if (it != input) return options(path, listOf(it)) }
        node["enum"]?.jsonArray?.let {
            spend(it.size)
            if (input !in it) return options(path, it)
        }
        if (input !is JsonPrimitive || input == JsonNull) return null
        if (input.isString) {
            val pattern = node["pattern"]
            if (pattern != null && !schema.matches(pattern, input.content)) {
                val kind = if ("integer" in types) "an integer" else "a number"
                return "`$path` expects $kind. Use a numeric value without units."
            }
        } else if (input.booleanOrNull == null) {
            val number = input.content.toBigDecimal()
            val min = node["minimum"]?.jsonPrimitive?.content
            val max = node["maximum"]?.jsonPrimitive?.content
            if (min != null && number < min.toBigDecimal()) return "`$path` must be at least ${min.take(60)}."
            if (max != null && number > max.toBigDecimal()) return "`$path` must be at most ${max.take(60)}."
        }
        return null
    }

    private fun section(
        parts: List<JsonObject>,
        strict: Boolean,
        input: JsonObject,
        path: String,
        depth: Int,
    ): String? {
        val properties = mutableMapOf<String, JsonElement>()
        for (part in parts) {
            val fields = part["properties"]?.jsonObject.orEmpty()
            spend(fields.size)
            properties.putAll(fields)
            for (key in part["required"]?.jsonArray.orEmpty()) {
                val name = key.jsonPrimitive.content
                if (name !in input) {
                    val types = fields[name]?.jsonObject?.let(schema::types).orEmpty()
                    return "`${child(path, name)}` is required. Add ${expected(types)}."
                }
            }
        }
        val names = parts.first()["propertyNames"]?.jsonObject
        val additional = parts.first()["additionalProperties"]?.jsonObject
        for ((key, value) in input) {
            val location = child(path, key)
            if (names != null) mismatch(names, JsonPrimitive(key), location)?.let { return it }
            val field = properties[key]?.jsonObject ?: additional
            if (field != null) {
                check(field, value, location, depth + 1)?.let { return it }
            } else if (strict || warning == null && parts.any { "properties" in it }) {
                val known = properties.keys.take(5).joinToString(", ") { safe(it) }
                val suggestion = if (known.isEmpty()) "Remove it." else "Check the spelling. Known keys include `$known`."
                val message = "Unknown key `$location`. $suggestion"
                if (strict) return message
                warning = "Warning: $message"
            }
        }
        return null
    }

    private fun list(node: JsonObject, values: JsonArray, path: String, depth: Int): String? {
        val items = node["items"]?.jsonObject ?: return null
        val unique = if ("uniqueItems" in node) mutableSetOf<JsonElement>() else null
        for ((index, item) in values.withIndex()) {
            val location = "$path[$index]"
            if (unique?.add(item) == false) return "`$location` is a duplicate. Remove the repeated item."
            check(items, item, location, depth + 1)?.let { return it }
        }
        return null
    }

    private fun conforms(type: String, input: JsonElement): Boolean = when (type) {
        "array" -> input is JsonArray
        "object" -> input is JsonObject
        "null" -> input == JsonNull
        "string" -> input is JsonPrimitive && input.isString
        "boolean" -> input is JsonPrimitive && !input.isString && input.booleanOrNull != null
        "number", "integer" -> input is JsonPrimitive && !input.isString &&
            input.content.toBigDecimalOrNull()?.let { type == "number" || it.scale() <= 0 } == true
        else -> false
    }

    private fun expected(types: List<String>) = when {
        types.isEmpty() -> "a value"
        "integer" in types -> "an integer"
        "number" in types && "boolean" !in types -> "a number"
        "boolean" in types && "number" !in types -> "a boolean"
        else -> "a value of type " + types.joinToString(" or ")
    }

    private fun options(path: String, values: Collection<JsonElement>): String {
        val examples = values.take(6).joinToString(", ") { safe(it.jsonPrimitive.content) }
        return "`$path` expects one of the defined choices. Try `$examples`."
    }

    private fun child(path: String, key: String) = "$path.${safe(key)}".takeLast(300)

    private fun safe(key: String) = key.take(60).replace(UNSAFE, "?")

    private companion object {
        val UNSAFE = Regex("[^a-zA-Z0-9._-]")
    }
}
