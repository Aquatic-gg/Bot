package gg.aquatic.bot.panel.auth

enum class Permission(val key: String) {
    DASHBOARD_VIEW("dashboard.view"),
    SESSIONS_MANAGE("sessions.manage"),
    PRODUCTS_MANAGE("products.manage"),
    ;

    companion object {
        fun fromKey(key: String): Permission? = entries.firstOrNull { it.key == key }
    }
}
