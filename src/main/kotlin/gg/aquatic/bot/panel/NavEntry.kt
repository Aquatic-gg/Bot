package gg.aquatic.bot.panel

import gg.aquatic.bot.panel.auth.Permission

/** A link in the panel navigation, shown only to staff holding [permission]. [path] is absolute, e.g. `/panel/sessions`. */
data class NavEntry(val label: String, val path: String, val permission: Permission)
