package gg.aquatic.bot.analysis.log

import gg.aquatic.bot.analysis.Fact

/**
 * What a server log says about the server that wrote it. [plugins] holds the first [EnvironmentDetector.MAX_PLUGINS]
 * as "<name> <version>" in log order, [pluginCount] how many the log loads in all. Every value comes from the log, so it is untrusted text.
 */
data class ServerEnvironment(
    val software: String?,
    val softwareVersion: String?,
    val minecraftVersion: String?,
    val plugins: List<String>,
    val pluginCount: Int,
) {
    fun toFacts(): List<Fact> {
        val facts = ArrayList<Fact>()
        if (software != null) facts += Fact("Software", listOfNotNull(software, softwareVersion).joinToString(" "))
        if (minecraftVersion != null) facts += Fact("Minecraft", minecraftVersion)
        if (plugins.isNotEmpty()) {
            val more = pluginCount - plugins.size
            facts += Fact("Plugins", plugins.joinToString(", ") + if (more > 0) " and $more more" else "")
        }
        return facts
    }
}
