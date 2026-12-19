package gg.aquatic.bot.config

import java.net.URI

object AssetEnvConfig {
    const val ASSET_STORAGE_ENDPOINT = "ASSET_STORAGE_ENDPOINT"
    const val ASSET_STORAGE_REGION = "ASSET_STORAGE_REGION"
    const val ASSET_STORAGE_BUCKET = "ASSET_STORAGE_BUCKET"
    const val ASSET_STORAGE_ACCESS_KEY = "ASSET_STORAGE_ACCESS_KEY"
    const val ASSET_STORAGE_SECRET_KEY = "ASSET_STORAGE_SECRET_KEY"
    const val ASSET_STORAGE_PATH_STYLE = "ASSET_STORAGE_PATH_STYLE"
    const val ASSET_MAX_BYTES = "ASSET_MAX_BYTES"
    const val ASSET_LINK_TTL_SECONDS = "ASSET_LINK_TTL_SECONDS"

    private val GROUP = listOf(
        ASSET_STORAGE_ENDPOINT,
        ASSET_STORAGE_REGION,
        ASSET_STORAGE_BUCKET,
        ASSET_STORAGE_ACCESS_KEY,
        ASSET_STORAGE_SECRET_KEY,
    )
    private val MAX_BYTES = (1L shl 20)..(2L shl 30)
    private val LINK_TTL = 60..900
    private const val MAX_VALUE_LENGTH = 256
    private val BUCKET = Regex("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")
    private val REGION = Regex("[A-Za-z0-9-]{1,32}")

    // A key goes into a signature and a header: printable characters only.
    private val CREDENTIAL = Regex("[\\x21-\\x7E]{1,$MAX_VALUE_LENGTH}")

    /** The storage variables are all or none; a problem names the variable and never quotes a value. */
    fun load(env: Map<String, String>, problems: MutableList<String>): AssetConfig {
        fun value(name: String): String? = env[name]?.trim().takeUnless { it.isNullOrEmpty() }

        val maxBytes = value(ASSET_MAX_BYTES)?.let { raw ->
            raw.toLongOrNull()?.takeIf { it in MAX_BYTES }.also {
                if (it == null) problems += "$ASSET_MAX_BYTES must be a whole number from ${MAX_BYTES.first} to ${MAX_BYTES.last}"
            }
        }
        val ttl = value(ASSET_LINK_TTL_SECONDS)?.let { raw ->
            raw.toIntOrNull()?.takeIf { it in LINK_TTL }.also {
                if (it == null) problems += "$ASSET_LINK_TTL_SECONDS must be a whole number from ${LINK_TTL.first} to ${LINK_TTL.last}"
            }
        }
        val pathStyle = value(ASSET_STORAGE_PATH_STYLE)?.let { raw ->
            when (raw.lowercase()) {
                "true" -> true
                "false" -> false
                else -> {
                    problems += "$ASSET_STORAGE_PATH_STYLE must be true or false"
                    null
                }
            }
        }
        return AssetConfig(
            storage = storage(::value, problems, pathStyle ?: true),
            maxBytes = maxBytes ?: AssetConfig.DEFAULT_MAX_BYTES,
            linkTtlSeconds = ttl ?: AssetConfig.DEFAULT_LINK_TTL_SECONDS,
        )
    }

    private fun storage(value: (String) -> String?, problems: MutableList<String>, pathStyle: Boolean): AssetStorageConfig? {
        val present = GROUP.filter { value(it) != null }
        if (present.isEmpty()) return null
        val missing = GROUP.filter { it !in present }
        if (missing.isNotEmpty()) {
            problems += "${missing.joinToString(", ")} must be set too: the asset storage variables are all or none"
            return null
        }
        val before = problems.size
        val endpoint = value(ASSET_STORAGE_ENDPOINT).orEmpty()
        if (!validEndpoint(endpoint)) problems += "$ASSET_STORAGE_ENDPOINT must be an https URL with a host and no credentials, path, query or fragment"
        val region = value(ASSET_STORAGE_REGION).orEmpty()
        if (!REGION.matches(region)) problems += "$ASSET_STORAGE_REGION must be letters, digits and dashes, at most 32 characters"
        val bucket = value(ASSET_STORAGE_BUCKET).orEmpty()
        if (!BUCKET.matches(bucket)) problems += "$ASSET_STORAGE_BUCKET must be a bucket name of 3 to 63 lowercase letters, digits, dots and dashes"
        val accessKey = value(ASSET_STORAGE_ACCESS_KEY).orEmpty()
        if (!CREDENTIAL.matches(accessKey)) problems += "$ASSET_STORAGE_ACCESS_KEY must be one token of printable characters without spaces, at most $MAX_VALUE_LENGTH long"
        val secretKey = value(ASSET_STORAGE_SECRET_KEY).orEmpty()
        if (!CREDENTIAL.matches(secretKey)) problems += "$ASSET_STORAGE_SECRET_KEY must be one token of printable characters without spaces, at most $MAX_VALUE_LENGTH long"
        if (problems.size > before) return null
        return AssetStorageConfig(endpoint.trimEnd('/'), region, bucket, accessKey, secretKey, pathStyle)
    }

    private fun validEndpoint(raw: String): Boolean {
        if (raw.length > MAX_VALUE_LENGTH) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        return uri.scheme == "https" &&
            !uri.host.isNullOrEmpty() &&
            uri.rawUserInfo == null &&
            uri.rawPath.orEmpty().trim('/').isEmpty() &&
            uri.rawQuery == null &&
            uri.rawFragment == null
    }
}
