package gg.aquatic.bot.release

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.time.Instant
import java.time.format.DateTimeParseException

/** Reads a release payload defensively: anything absent, of another type or out of shape makes the whole event null. */
object ReleaseEventParser {
    private const val MAX_NAME = 256
    private val TAG = Regex("[0-9A-Za-z][0-9A-Za-z.+_-]{0,63}")
    private val REPO = Regex("[A-Za-z0-9._-]{1,100}/[A-Za-z0-9._-]{1,100}")
    private val ACTION = Regex("[a-z_]{1,32}")

    fun parse(bytes: ByteArray): ReleaseEvent? {
        val root = try {
            Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
        } catch (malformed: IllegalArgumentException) {
            null
        } ?: return null
        val release = root["release"] as? JsonObject ?: return null
        val repository = (root["repository"] as? JsonObject)?.text("full_name")?.takeIf { REPO.matches(it) }?.lowercase() ?: return null
        val action = root.text("action")?.takeIf { ACTION.matches(it) } ?: return null
        val tag = release.text("tag_name")?.takeIf { TAG.matches(it) } ?: return null
        val draft = release.flag("draft") ?: return null
        val prerelease = release.flag("prerelease") ?: return null
        val url = release["html_url"].takeUnless { it == null || it is JsonNull }?.let { element ->
            element.string()?.takeIf { it.startsWith("https://github.com/${repository}/releases/", ignoreCase = true) } ?: return null
        }
        val name = release["name"].takeUnless { it == null || it is JsonNull }?.let { it.string() ?: return null }
        val body = release["body"].takeUnless { it == null || it is JsonNull }?.let { it.string() ?: return null }
        val published = release["published_at"].takeUnless { it == null || it is JsonNull }?.let { element ->
            try {
                Instant.parse(element.string() ?: return null)
            } catch (malformed: DateTimeParseException) {
                return null
            }
        }
        return ReleaseEvent(action, repository, tag, name?.take(MAX_NAME), body.orEmpty(), url, published, draft, prerelease)
    }

    private fun JsonObject.text(key: String): String? = this[key].string()

    private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
}
