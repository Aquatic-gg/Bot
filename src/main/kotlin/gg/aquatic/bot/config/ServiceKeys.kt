package gg.aquatic.bot.config

/** The HMAC keys of the services allowed to call the write API, by key id. Several are valid at once so a key can be rotated. */
class ServiceKeys(private val secrets: Map<String, ByteArray>) {
    val ids: Set<String> get() = secrets.keys

    fun secret(id: String): ByteArray? = secrets[id]

    override fun toString(): String = "ServiceKeys(ids=${secrets.keys.sorted()}, secrets=<redacted>)"
}
