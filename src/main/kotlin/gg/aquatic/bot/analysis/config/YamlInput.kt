package gg.aquatic.bot.analysis.config

import gg.aquatic.bot.analysis.AnalysisInput
import gg.aquatic.bot.analysis.AnalysisLimits
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.events.DocumentEndEvent
import org.snakeyaml.engine.v2.events.DocumentStartEvent
import org.snakeyaml.engine.v2.events.Event
import org.snakeyaml.engine.v2.events.MappingEndEvent
import org.snakeyaml.engine.v2.events.MappingStartEvent
import org.snakeyaml.engine.v2.events.NodeEvent
import org.snakeyaml.engine.v2.events.ScalarEvent
import org.snakeyaml.engine.v2.events.SequenceEndEvent
import org.snakeyaml.engine.v2.events.SequenceStartEvent
import org.snakeyaml.engine.v2.events.StreamEndEvent
import org.snakeyaml.engine.v2.events.StreamStartEvent

/** Consume events directly so no input can build an alias graph or a deeper tree than we will visit. */
internal class YamlInput private constructor(private val events: Iterator<Event>) {
    private var remaining = MAX_NODES

    private fun document(): JsonElement {
        require(events.next() is StreamStartEvent && events.next() is DocumentStartEvent)
        val root = value(events.next(), 0)
        require(events.next() is DocumentEndEvent && events.next() is StreamEndEvent)
        return root
    }

    private fun value(event: Event, depth: Int): JsonElement {
        require(--remaining >= 0 && event is NodeEvent && event.anchor.isEmpty)
        return when (event) {
            is MappingStartEvent -> {
                require(depth < MAX_DEPTH && event.tag.isEmpty)
                val entries = linkedMapOf<String, JsonElement>()
                var key = events.next()
                while (key !is MappingEndEvent) {
                    require(key is ScalarEvent && key.anchor.isEmpty && key.tag.isEmpty)
                    require(key.value.isNotBlank() && key.value.length <= 128 && key.value !in entries)
                    entries[key.value] = value(events.next(), depth + 1)
                    key = events.next()
                }
                JsonObject(entries)
            }
            is SequenceStartEvent -> {
                require(depth < MAX_DEPTH && event.tag.isEmpty)
                val entries = mutableListOf<JsonElement>()
                var item = events.next()
                while (item !is SequenceEndEvent) {
                    entries += value(item, depth + 1)
                    item = events.next()
                }
                JsonArray(entries)
            }
            is ScalarEvent -> {
                require(event.tag.isEmpty && event.value.length <= AnalysisLimits.MAX_LINE)
                if (event.isPlain) plain(event.value) else JsonPrimitive(event.value)
            }
            else -> throw IllegalArgumentException()
        }
    }

    private fun plain(value: String): JsonPrimitive = when (value) {
        "", "~", "null", "Null", "NULL" -> JsonNull
        "true", "True", "TRUE" -> JsonPrimitive(true)
        "false", "False", "FALSE" -> JsonPrimitive(false)
        else -> {
            val number = when {
                HEX.matches(value) -> value.drop(2).toBigInteger(16).toBigDecimal()
                OCTAL.matches(value) -> value.drop(2).toBigInteger(8).toBigDecimal()
                else -> value.toBigDecimalOrNull()
            }?.stripTrailingZeros()
            if (number == null) JsonPrimitive(value) else JsonPrimitive(number)
        }
    }

    companion object {
        private const val MAX_BYTES = AnalysisLimits.YAML_BYTES
        private const val MAX_DEPTH = 24
        private const val MAX_NODES = 8192
        private val HEX = Regex("0x[0-9a-fA-F]+")
        private val OCTAL = Regex("0o[0-7]+")
        private val settings = LoadSettings.builder().setCodePointLimit(MAX_BYTES).setMaxAliasesForCollections(0).build()

        fun parse(input: AnalysisInput): JsonElement {
            require(input.lines.sumOf { it.length.toLong() + 1 } <= MAX_BYTES + 1L)
            val text = input.lines.joinToString("\n")
            require(text.isNotBlank() && '\uFFFD' !in text && text.encodeToByteArray().size <= MAX_BYTES)
            return YamlInput(Parse(settings).parseString(text).iterator()).document()
        }
    }
}
