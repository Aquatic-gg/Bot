package gg.aquatic.bot.api

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The error codes of the API; [code] is the wire value clients switch on, so it never changes once released. */
enum class ApiError(val code: String, val status: HttpStatusCode) {
    NOT_FOUND("not_found", HttpStatusCode.NotFound),
    RATE_LIMITED("rate_limited", HttpStatusCode.TooManyRequests),
    BAD_REQUEST("bad_request", HttpStatusCode.BadRequest),
    INVALID_FIELD("invalid_field", HttpStatusCode.BadRequest),
    PAYLOAD_TOO_LARGE("payload_too_large", HttpStatusCode.PayloadTooLarge),
    UNAUTHENTICATED("unauthenticated", HttpStatusCode.Unauthorized),
    FORBIDDEN("forbidden", HttpStatusCode.Forbidden),
    DISCORD_UNAVAILABLE("discord_unavailable", HttpStatusCode.ServiceUnavailable),
    INTERNAL("internal", HttpStatusCode.InternalServerError),
    UNAVAILABLE("unavailable", HttpStatusCode.ServiceUnavailable),
    SLUG_TAKEN("slug_taken", HttpStatusCode.Conflict),
    SLUG_LOCKED("slug_locked", HttpStatusCode.Conflict),
    ALREADY_ARCHIVED("already_archived", HttpStatusCode.Conflict),
    LISTING_MISSING("listing_missing", HttpStatusCode.NotFound),
    NOTHING_TO_CHANGE("nothing_to_change", HttpStatusCode.Conflict),
    SELF_ACTION("self_action", HttpStatusCode.Forbidden),
    ALREADY_GRANTING("already_granting", HttpStatusCode.Conflict),
    NOTHING_TO_REVOKE("nothing_to_revoke", HttpStatusCode.Conflict),
    NO_LICENSE("no_license", HttpStatusCode.NotFound),
    NO_EXPIRY("no_expiry", HttpStatusCode.Conflict),
    NOT_SUBUSER("not_subuser", HttpStatusCode.NotFound),
    ALREADY_ACTIVE("already_active", HttpStatusCode.Conflict),
    NOT_ACTIVE("not_active", HttpStatusCode.Conflict),
    PROTECTED_MEMBER("protected_member", HttpStatusCode.Forbidden),
    OUTRANKED("outranked", HttpStatusCode.Forbidden),
    NOT_IN_GUILD("not_in_guild", HttpStatusCode.Conflict),
    REVIEW_VISIBLE("review_visible", HttpStatusCode.Conflict),
    REVIEW_DELETED("review_deleted", HttpStatusCode.Conflict),
    INVALID_ROWS("invalid_rows", HttpStatusCode.BadRequest),
    FILE_MISMATCH("file_mismatch", HttpStatusCode.UnprocessableEntity),
    FILE_MISSING("file_missing", HttpStatusCode.UnprocessableEntity),
    UPLOAD_EXPIRED("upload_expired", HttpStatusCode.Conflict),
    ;

    /** Body `{"error":"<code>"}`, plus `"field"` when the error is about one request field. */
    suspend fun respond(call: ApplicationCall, field: String? = null) {
        val body = JsonObject(
            buildMap {
                put("error", JsonPrimitive(code))
                if (field != null) put("field", JsonPrimitive(field))
            },
        )
        call.respondText(body.toString(), ContentType.Application.Json, status)
    }
}
