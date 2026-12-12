package gg.aquatic.bot.panel.screen

import gg.aquatic.bot.panel.NavEntry
import gg.aquatic.bot.panel.PanelRouting
import gg.aquatic.bot.panel.PanelScreen
import gg.aquatic.bot.panel.auth.Permission
import kotlinx.html.p

class DashboardScreen : PanelScreen {
    override val navigation = listOf(NavEntry("Dashboard", "/panel", Permission.DASHBOARD_VIEW))

    override fun PanelRouting.install() {
        for (path in listOf("", "/")) {
            page(path, Permission.DASHBOARD_VIEW) {
                respondPage("Dashboard") {
                    p { +"Signed in as Discord user ${staff.userId}." }
                }
            }
        }
    }
}
