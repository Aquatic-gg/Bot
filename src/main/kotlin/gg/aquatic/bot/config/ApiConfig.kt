package gg.aquatic.bot.config

/**
 * The public HTTP API. It is always served; [rebuildHook] is the optional outgoing notification and [serviceKeys]
 * switches the signed write API on.
 */
data class ApiConfig(
    val trustProxy: Boolean = false,
    val rebuildHook: RebuildHookConfig? = null,
    val serviceKeys: ServiceKeys? = null,
)
