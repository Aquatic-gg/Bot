package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.ServiceAuth
import gg.aquatic.bot.api.service.SignedBody
import gg.aquatic.bot.api.service.StaffAuthorizer
import gg.aquatic.bot.api.write.PathParams
import gg.aquatic.bot.api.write.WriteBody
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.reviews.ReviewFilter
import gg.aquatic.bot.reviews.ReviewOrigin
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.importing.ImportBatch
import gg.aquatic.bot.reviews.importing.ReviewImportResult
import gg.aquatic.bot.reviews.importing.ReviewImporter
import gg.aquatic.bot.reviews.moderation.ReviewModeration
import gg.aquatic.bot.reviews.moderation.ReviewModerationResult
import gg.aquatic.bot.reviews.moderation.ReviewSearch
import gg.aquatic.bot.reviews.store.ReviewCursor
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory

/**
 * Review moderation for the website's admin tooling. A call is trusted only with a valid service signature and
 * `reviews.moderate` held in Discord right now. Every write carries the staff member's reason into the audit entry; the
 * list is a signed POST so every filter and the paging position come from the signed body, and it is recorded as an access.
 * The import takes a larger body than every other signed route, which keep [SignedBody.MAX_BYTES].
 */
class ReviewAdminRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val search: ReviewSearch,
    private val moderation: ReviewModeration,
    private val importer: ReviewImporter,
    private val catalog: ProductCatalog,
    private val rejections: RejectionAudit,
    guard: ApiRateGuard,
) : HttpRoutes {
    private sealed interface Reply {
        data class Ok(val body: JsonObject) : Reply

        data class Refused(val error: ApiError) : Reply

        data class InvalidRows(val body: JsonObject) : Reply
    }

    private val logger = LoggerFactory.getLogger(ReviewAdminRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        post(ApiEndpoint.SEARCH_REVIEWS.path) { list(call) }
        post(ApiEndpoint.HIDE_REVIEW.path) {
            write(call, ApiEndpoint.HIDE_REVIEW, SignedBody.MAX_BYTES) { actor, bytes ->
                val reason = WriteBody.parse(bytes, emptySet()).reason()
                switched(moderation.hide(actor, reason, PathParams.id(call, REVIEW_ID)))
            }
        }
        post(ApiEndpoint.RESTORE_REVIEW.path) {
            write(call, ApiEndpoint.RESTORE_REVIEW, SignedBody.MAX_BYTES) { actor, bytes ->
                val reason = WriteBody.parse(bytes, emptySet()).reason()
                switched(moderation.restore(actor, reason, PathParams.id(call, REVIEW_ID)))
            }
        }
        delete(ApiEndpoint.DELETE_REVIEW.path) {
            write(call, ApiEndpoint.DELETE_REVIEW, SignedBody.MAX_BYTES) { actor, bytes ->
                val reason = WriteBody.parse(bytes, emptySet()).reason()
                val id = PathParams.id(call, REVIEW_ID)
                when (val result = moderation.delete(actor, reason, id)) {
                    is ReviewModerationResult.Changed -> Reply.Ok(ReviewAdminJson.deleted(id, already = false))
                    ReviewModerationResult.AlreadyDeleted -> Reply.Ok(ReviewAdminJson.deleted(id, already = true))
                    ReviewModerationResult.StillVisible -> Reply.Refused(ApiError.REVIEW_VISIBLE)
                    ReviewModerationResult.NotFound -> Reply.Refused(ApiError.NOT_FOUND)
                    is ReviewModerationResult.Unchanged -> Reply.Ok(ReviewAdminJson.review(result.review))
                }
            }
        }
        post(ApiEndpoint.IMPORT_REVIEWS.path) {
            write(call, ApiEndpoint.IMPORT_REVIEWS, IMPORT_MAX_BYTES) { actor, bytes ->
                when (val parsed = ImportBatch.parse(WriteBody.root(bytes))) {
                    is ImportBatch.Parse.Invalid -> Reply.InvalidRows(ReviewAdminJson.invalidRows(parsed.problems))
                    is ImportBatch.Parse.Ok -> when (val result = importer.import(actor, parsed.batch)) {
                        is ReviewImportResult.Imported -> Reply.Ok(ReviewAdminJson.imported(result.rows))
                        is ReviewImportResult.InvalidRows -> Reply.InvalidRows(ReviewAdminJson.invalidRows(result.problems))
                    }
                }
            }
        }
    }

    private fun switched(result: ReviewModerationResult): Reply = when (result) {
        is ReviewModerationResult.Changed -> Reply.Ok(ReviewAdminJson.review(result.review))
        is ReviewModerationResult.Unchanged -> Reply.Ok(ReviewAdminJson.review(result.review))
        ReviewModerationResult.AlreadyDeleted -> Reply.Refused(ApiError.REVIEW_DELETED)
        ReviewModerationResult.StillVisible -> Reply.Refused(ApiError.REVIEW_VISIBLE)
        ReviewModerationResult.NotFound -> Reply.Refused(ApiError.NOT_FOUND)
    }

    private suspend fun list(call: ApplicationCall) {
        val endpoint = ApiEndpoint.SEARCH_REVIEWS
        val access = StaffAuthorizer.Access.READ
        if (!authorizer.admit(call, endpoint, access)) return
        val bytes = authorizer.body(call, endpoint, access) ?: return
        val caller = authorizer.authorize(call, endpoint, bytes, Permission.REVIEWS_MODERATE, access) ?: return
        try {
            val body = WriteBody.parse(bytes, FIELDS, reasonAllowed = false)
            val limit = body.optionalInt(LIMIT) ?: DEFAULT_LIMIT
            if (limit > MAX_LIMIT) {
                rejections.readDenied(endpoint.path, caller.actor.discordUserId, "limit_exceeded")
                return ApiError.INVALID_FIELD.respond(call, LIMIT)
            }
            if (limit < 1) throw WriteBody.Invalid(ApiError.INVALID_FIELD, LIMIT)
            val rating = body.optionalInt(RATING)?.also { if (it !in 1..5) throw WriteBody.Invalid(ApiError.INVALID_FIELD, RATING) }
            val state = body.optionalString(STATE)?.let { raw -> ReviewState.entries.firstOrNull { it.name == raw } ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, STATE) }
            val origin = body.optionalString(ORIGIN)?.let { raw -> ReviewOrigin.entries.firstOrNull { it.name == raw } ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, ORIGIN) }
            val after = body.optionalString(CURSOR)?.let { ReviewCursor.parse(it) ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, CURSOR) }
            val slug = body.optionalString(PRODUCT)?.let { raw ->
                when (val checked = ProductRules.slug(raw.trim())) {
                    is Validation.Valid -> checked.value
                    is Validation.Invalid -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, PRODUCT)
                }
            }
            val product = slug?.let { catalog.admin(it) ?: return ApiError.NOT_FOUND.respond(call) }
            val page = search.search(caller.actor, caller.roleIds, ReviewFilter(product?.id, rating, state, origin), limit, after, endpoint.path)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(ReviewAdminJson.page(page).toString(), ContentType.Application.Json, HttpStatusCode.OK)
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("A review search over the API failed for staff member {}", caller.actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    private suspend fun write(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        maxBytes: Int,
        run: suspend (Actor.Staff, ByteArray) -> Reply,
    ) {
        val access = StaffAuthorizer.Access.WRITE
        if (!authorizer.admit(call, endpoint, access)) return
        val bytes = authorizer.body(call, endpoint, access, maxBytes) ?: return
        val actor = authorizer.authorize(call, endpoint, bytes, Permission.REVIEWS_MODERATE, access)?.actor ?: return
        try {
            when (val reply = run(actor, bytes)) {
                is Reply.Ok -> {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(reply.body.toString(), ContentType.Application.Json, HttpStatusCode.OK)
                }
                is Reply.Refused -> reply.error.respond(call)
                is Reply.InvalidRows -> call.respondText(reply.body.toString(), ContentType.Application.Json, ApiError.INVALID_ROWS.status)
            }
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("A review write over the API failed for staff member {}", actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    internal companion object {
        private const val REVIEW_ID = "reviewId"
        private const val PRODUCT = "product"
        private const val RATING = "rating"
        private const val STATE = "state"
        private const val ORIGIN = "origin"
        private const val LIMIT = "limit"
        private const val CURSOR = "cursor"
        private const val DEFAULT_LIMIT = 20
        private const val MAX_LIMIT = 50
        const val IMPORT_MAX_BYTES = 512 * 1024

        /** The body fields the search reads; the contract test holds the spec to them. */
        val FIELDS = setOf(PRODUCT, RATING, STATE, ORIGIN, LIMIT, CURSOR)
    }
}
