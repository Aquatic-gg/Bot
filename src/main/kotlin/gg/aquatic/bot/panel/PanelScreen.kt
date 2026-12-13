package gg.aquatic.bot.panel

/**
 * A feature of the panel. Register routes through [PanelRouting], which only offers calls that name a permission, so
 * a screen cannot expose an open route. Add [navigation] entries to show the screen in the menu.
 */
fun interface PanelScreen {
    fun PanelRouting.install()

    val navigation: List<NavEntry> get() = emptyList()
}
