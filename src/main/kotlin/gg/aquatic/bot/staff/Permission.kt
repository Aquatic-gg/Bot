package gg.aquatic.bot.staff

enum class Permission(val key: String) {
    DASHBOARD_VIEW("dashboard.view"),
    SESSIONS_MANAGE("sessions.manage"),
    PRODUCTS_MANAGE("products.manage"),
    LICENSES_READ("licenses.read"),
    LICENSES_MANAGE("licenses.manage"),
    PUNISHMENTS_MANAGE("punishments.manage"),
    AUDIT_READ("audit.read"),
    TICKETS_READ("tickets.read"),
    REVIEWS_MODERATE("reviews.moderate"),
    ASSETS_READ("assets.read"),
    ASSETS_MANAGE("assets.manage"),
    ;

    companion object {
        fun fromKey(key: String): Permission? = entries.firstOrNull { it.key == key }
    }
}
