package gg.aquatic.bot.config

/** The public HTTP API. It is always served; [rebuildHook] is the optional outgoing notification. */
data class ApiConfig(
    val trustProxy: Boolean = false,
    val rebuildHook: RebuildHookConfig? = null,
)
