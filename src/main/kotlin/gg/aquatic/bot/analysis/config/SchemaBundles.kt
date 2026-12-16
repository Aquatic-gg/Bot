package gg.aquatic.bot.analysis.config

import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Operator-installed bundles only. The config path selects an index row and never becomes a filesystem path. */
internal class SchemaBundles(private val root: Path, private val clock: TimeSource = TimeSource.Monotonic) {
    private data class Request(val slug: String, val version: String, val path: String?)
    private val cache = LinkedHashMap<Request, Pair<TimeMark, WavesSchema>>()
    private val mutex = Mutex()

    suspend fun select(slug: String, version: String, path: String?): WavesSchema? {
        require((ProductRules.slug(slug) as? Validation.Valid)?.value == slug)
        require(VERSION.matches(version))
        val key = Request(slug, version, path?.replace('\\', '/'))
        key.path?.let { require(relative(it) && '*' !in it) }
        return mutex.withLock {
            cache[key]?.let { (start, schema) -> if (start.elapsedNow() < TTL) return schema }
            val schema = WavesSchema(read(key) ?: return null)
            if (cache.size == MAX_CACHED) cache.remove(cache.keys.first())
            cache[key] = clock.markNow() to schema
            schema
        }
    }

    private fun read(request: Request): JsonObject? {
        val dir = root.resolve(request.slug)
        val file = dir.resolve(request.version + ".zip")
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        require(Files.size(file) <= MAX_ZIP)
        return ZipFile(file.toFile()).use { zip ->
            require(zip.size() in 2..129)
            val names = zip.entries().asSequence().map { it.name }.toSet()
            require(names.size == zip.size())
            val index = zip.document("index.json")
            require(index["format"] == JsonPrimitive(1))
            require(index["version"] == JsonPrimitive(request.version))
            val plugin = index.getValue("plugin").jsonPrimitive
            require(plugin.isString && normalize(plugin.content) == normalize(request.slug))
            val files = index.getValue("files").jsonArray
            require(files.size == zip.size() - 1)
            val seen = mutableSetOf<String>()
            val matches = files.mapNotNull { item ->
                val row = item.jsonObject
                val id = row.getValue("id").jsonPrimitive
                val name = id.content + ".schema.json"
                require(id.isString && ID.matches(id.content) && seen.add(name) && name in names)
                require(row["schema"] == JsonPrimitive(name))
                val path = row.getValue("path").jsonPrimitive
                require(path.isString)
                val pattern = path.content.replace('\\', '/')
                require(relative(pattern) && '*' !in pattern.substringBeforeLast('/', ""))
                name.takeIf { request.path == null || matches(pattern, request.path) }
            }
            matches.singleOrNull()?.let { zip.document(it) }
        }
    }

    private fun ZipFile.document(name: String): JsonObject {
        val entry = requireNotNull(getEntry(name))
        require(entry.size in 1..MAX_JSON.toLong())
        val bytes = getInputStream(entry).use { it.readNBytes(MAX_JSON + 1) }
        require(bytes.size.toLong() == entry.size && CRC32().apply { update(bytes) }.value == entry.crc)
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun normalize(name: String) = name.lowercase().replace(" ", "").replace("-", "")

    private fun relative(path: String) = path.length in 1..256 && ':' !in path &&
        path.split('/').none { it.isBlank() || it == "." || it == ".." }

    private fun matches(pattern: String, path: String): Boolean {
        if ('/' in path && path.substringBeforeLast('/') != pattern.substringBeforeLast('/', "")) return false
        val filename = path.substringAfterLast('/')
        val parts = pattern.substringAfterLast('/').split('*')
        if (parts.size == 1) return filename == parts.first()
        if (!filename.startsWith(parts.first()) || !filename.endsWith(parts.last())) return false
        var position = parts.first().length
        for (part in parts.drop(1).dropLast(1)) {
            val start = filename.indexOf(part, position)
            if (start < 0) return false
            position = start + part.length
        }
        return position <= filename.length - parts.last().length
    }

    private companion object {
        const val MAX_ZIP = 4L * 1024 * 1024
        const val MAX_JSON = 512 * 1024
        const val MAX_CACHED = 8
        val TTL = 5.minutes
        val VERSION = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,99}")
        val ID = Regex("[a-z0-9][a-z0-9._-]*")
    }
}
