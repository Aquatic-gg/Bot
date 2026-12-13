package gg.aquatic.bot.api

/** Every route of the HTTP API, the single list the routes and the OpenAPI document are checked against. */
enum class ApiEndpoint(val method: String, val path: String) {
    LIST_PRODUCTS("GET", "/api/v1/products"),
    GET_PRODUCT("GET", "/api/v1/products/{slug}"),
    OPENAPI("GET", "/api/v1/openapi.json"),
}
