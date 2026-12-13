package gg.aquatic.bot.panel.web

import gg.aquatic.bot.panel.NavEntry
import gg.aquatic.bot.panel.session.StaffSession
import kotlinx.html.FlowContent
import kotlinx.html.HTML
import kotlinx.html.a
import kotlinx.html.body
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.h1
import kotlinx.html.head
import kotlinx.html.link
import kotlinx.html.main
import kotlinx.html.meta
import kotlinx.html.nav
import kotlinx.html.script
import kotlinx.html.title
import kotlinx.html.lang

/** The page frame. No inline script or style: the content security policy forbids both. */
object Layout {
    private const val HTMX_CONFIG =
        """{"includeIndicatorStyles":false,"allowEval":false,"allowScriptTags":false,"selfRequestsOnly":true,"historyCacheSize":0,""" +
            """"responseHandling":[{"code":"204","swap":false},{"code":"[23]..","swap":true},{"code":"422","swap":true},""" +
            """{"code":"[45]..","swap":false,"error":true}]}"""

    /** [staff] is null for pages shown before login; the navigation then stays empty and no CSRF token is emitted. */
    fun render(html: HTML, title: String, staff: StaffSession?, navigation: List<NavEntry>, content: FlowContent.() -> Unit) {
        html.lang = "en"
        html.head {
            meta(charset = "utf-8")
            meta(name = "viewport", content = "width=device-width, initial-scale=1")
            meta(name = "htmx-config", content = HTMX_CONFIG)
            title("$title - Aquatic panel")
            link(rel = "stylesheet", href = "/panel/static/panel.css")
            script(src = "/panel/static/htmx.min.js") { attributes["defer"] = "defer" }
        }
        html.body {
            if (staff != null) attributes["hx-headers"] = """{"X-CSRF-Token":"${staff.csrfToken}"}"""
            if (staff != null) {
                nav {
                    for (entry in navigation) {
                        if (entry.permission in staff.permissions) a(href = entry.path) { +entry.label }
                    }
                    button {
                        attributes["hx-post"] = "/panel/logout"
                        +"Log out"
                    }
                }
            }
            main {
                h1 { +title }
                div { content() }
            }
        }
    }
}
