package gg.aquatic.bot.analysis.log

/** Reads the server software, Minecraft version and loaded plugins from the startup lines of a server log. */
object EnvironmentDetector {
    const val MAX_PLUGINS = 15

    private val software = Regex("""This server is running ([\w.\-]{1,32}) version (\S{1,60})""")
    private val minecraftInline = Regex("""\(MC: ([\w.\-]{1,32})\)""")
    private val minecraftStart = Regex("""Starting minecraft server version ([\w.\-]{1,32})""")
    private val plugin = Regex("""Loading (?:server plugin )?([\w\-]{1,64}) v(\S{1,40})""")

    fun detect(lines: List<String>): ServerEnvironment {
        var name: String? = null
        var version: String? = null
        var minecraft: String? = null
        val plugins = LinkedHashMap<String, String>()
        for (line in lines) {
            if (name == null) {
                val running = software.find(line)
                if (running != null) {
                    name = running.groupValues[1]
                    version = running.groupValues[2]
                    if (minecraft == null) minecraft = minecraftInline.find(line)?.groupValues?.get(1)
                }
            }
            if (minecraft == null) minecraft = minecraftStart.find(line)?.groupValues?.get(1)
            val loading = plugin.find(line)
            if (loading != null) plugins.putIfAbsent(loading.groupValues[1], loading.groupValues[2])
        }
        val listed = plugins.entries.take(MAX_PLUGINS).map { "${it.key} ${it.value}" }
        return ServerEnvironment(name, version, minecraft, listed, plugins.size)
    }
}
