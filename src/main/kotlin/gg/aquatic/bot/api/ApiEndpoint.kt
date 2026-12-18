package gg.aquatic.bot.api

/** Every route of the HTTP API, the single list the routes and the OpenAPI document are checked against. */
enum class ApiEndpoint(val method: String, val path: String) {
    LIST_PRODUCTS("GET", "/api/v1/products"),
    GET_PRODUCT("GET", "/api/v1/products/{slug}"),
    OPENAPI("GET", "/api/v1/openapi.json"),
    CREATE_PRODUCT("POST", "/api/v1/admin/products"),
    UPDATE_PRODUCT("PATCH", "/api/v1/admin/products/{slug}"),
    ARCHIVE_PRODUCT("POST", "/api/v1/admin/products/{slug}/archive"),
    SET_LISTING("PUT", "/api/v1/admin/products/{slug}/listings/{marketplace}"),
    REMOVE_LISTING("DELETE", "/api/v1/admin/products/{slug}/listings/{marketplace}"),
    REFRESH_LISTING_VERSION("POST", "/api/v1/admin/products/{slug}/listings/{marketplace}/refresh"),
    STAFF_PERMISSIONS("GET", "/api/v1/admin/permissions"),
    SEARCH_TICKETS("POST", "/api/v1/admin/tickets/search"),
    LOOKUP_USER("GET", "/api/v1/admin/users/{userId}"),
    GET_LICENSE("GET", "/api/v1/admin/licenses/{licenseId}"),
    GRANT_LICENSE("POST", "/api/v1/admin/users/{userId}/licenses/{slug}"),
    REVOKE_LICENSE("POST", "/api/v1/admin/users/{userId}/licenses/{slug}/revoke"),
    EXTEND_LICENSE("POST", "/api/v1/admin/users/{userId}/licenses/{slug}/extend"),
    REMOVE_SUBUSER("DELETE", "/api/v1/admin/users/{userId}/licenses/{slug}/subusers/{subuserId}"),
    LIST_PUNISHMENTS("GET", "/api/v1/admin/users/{userId}/punishments"),
    PUNISH("POST", "/api/v1/admin/users/{userId}/punishments"),
    PARDON_PUNISHMENT("POST", "/api/v1/admin/punishments/{punishmentId}/pardon"),
    SEARCH_AUDIT("POST", "/api/v1/admin/audit/search"),
    SEARCH_LICENSES("POST", "/api/v1/admin/licenses/search"),
    SEARCH_SUBUSERS("POST", "/api/v1/admin/subusers/search"),
    SEARCH_PUNISHMENTS("POST", "/api/v1/admin/punishments/search"),
}
