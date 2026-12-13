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
    STAFF_PERMISSIONS("GET", "/api/v1/admin/permissions"),
}
