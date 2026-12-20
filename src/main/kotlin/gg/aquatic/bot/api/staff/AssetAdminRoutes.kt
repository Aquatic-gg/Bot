package gg.aquatic.bot.api.staff

import gg.aquatic.bot.api.ApiEndpoint
import gg.aquatic.bot.api.ApiError
import gg.aquatic.bot.api.ApiRateGuard
import gg.aquatic.bot.api.service.RejectionAudit
import gg.aquatic.bot.api.service.ReplayGuard
import gg.aquatic.bot.api.service.RequestSignature
import gg.aquatic.bot.api.service.ServiceAuth
import gg.aquatic.bot.api.service.StaffAuthorizer
import gg.aquatic.bot.api.service.StaffCaller
import gg.aquatic.bot.api.write.PathParams
import gg.aquatic.bot.api.write.WriteBody
import gg.aquatic.bot.assets.AssetAccess
import gg.aquatic.bot.assets.AssetChange
import gg.aquatic.bot.assets.AssetFilter
import gg.aquatic.bot.assets.AssetInput
import gg.aquatic.bot.assets.AssetKind
import gg.aquatic.bot.assets.AssetPatch
import gg.aquatic.bot.assets.AssetUploadState
import gg.aquatic.bot.assets.StaffAsset
import gg.aquatic.bot.assets.UploadCompletion
import gg.aquatic.bot.assets.grant.GrantFilter
import gg.aquatic.bot.assets.grant.GrantResult
import gg.aquatic.bot.assets.grant.RevokeResult
import gg.aquatic.bot.assets.storage.FileNames
import gg.aquatic.bot.assets.storage.ObjectKeys
import gg.aquatic.bot.assets.storage.StoredCheck
import gg.aquatic.bot.assets.unlock.ReviewCheckFilter
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.http.HttpRoutes
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import gg.aquatic.bot.staff.Permission
import gg.aquatic.bot.staff.RolePermissions
import gg.aquatic.bot.staff.StaffDirectory
import gg.aquatic.bot.staff.audit.StaffAuditAction
import gg.aquatic.bot.staff.audit.StaffAuditEvent
import gg.aquatic.bot.staff.audit.StaffAuditOutcome
import gg.aquatic.bot.staff.audit.StaffAuditTrail
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration

/**
 * Free assets for the website's admin tooling. A call is trusted only with a valid service signature and `assets.read` (the
 * two lists) or `assets.manage` (every write) held in Discord right now. Every filter and the paging position come from the
 * signed body, so a query string has no effect. The answers of the upload route carry a presigned URL: they are never
 * logged, audited or cached.
 */
class AssetAdminRoutes(
    signature: RequestSignature,
    replay: ReplayGuard,
    directory: StaffDirectory,
    permissions: RolePermissions,
    private val services: AssetAdminServices,
    private val catalog: ProductCatalog,
    private val trail: StaffAuditTrail,
    private val rejections: RejectionAudit,
    guard: ApiRateGuard,
    private val clock: Clock,
) : HttpRoutes {
    private sealed interface Reply {
        data class Ok(val body: JsonObject) : Reply

        data class Refused(val error: ApiError, val field: String? = null) : Reply
    }

    private val logger = LoggerFactory.getLogger(AssetAdminRoutes::class.java)
    private val authorizer = StaffAuthorizer(ServiceAuth(signature, replay, guard), directory, permissions, rejections)

    override fun Route.install() {
        post(ApiEndpoint.SEARCH_ASSETS.path) {
            serve(call, ApiEndpoint.SEARCH_ASSETS, Permission.ASSETS_READ, StaffAuthorizer.Access.READ) { caller, bytes -> searchAssets(caller, bytes) }
        }
        post(ApiEndpoint.CREATE_ASSET.path) {
            serve(call, ApiEndpoint.CREATE_ASSET, Permission.ASSETS_MANAGE, StaffAuthorizer.Access.WRITE) { caller, bytes -> create(caller, bytes) }
        }
        post(ApiEndpoint.UPDATE_ASSET.path) {
            serve(call, ApiEndpoint.UPDATE_ASSET, Permission.ASSETS_MANAGE, StaffAuthorizer.Access.WRITE) { caller, bytes ->
                update(caller, bytes, PathParams.id(call, ASSET_ID))
            }
        }
        post(ApiEndpoint.ARCHIVE_ASSET.path) {
            serve(call, ApiEndpoint.ARCHIVE_ASSET, Permission.ASSETS_MANAGE, StaffAuthorizer.Access.WRITE) { caller, bytes ->
                val reason = WriteBody.parse(bytes, emptySet()).reason()
                val id = PathParams.id(call, ASSET_ID)
                when (services.store.archive(caller.actor, reason, id)) {
                    is AssetChange.Changed -> asset(id)
                    is AssetChange.Unchanged -> Reply.Refused(ApiError.ALREADY_ARCHIVED)
                    AssetChange.Missing -> Reply.Refused(ApiError.NOT_FOUND)
                    AssetChange.Inconsistent -> Reply.Refused(ApiError.INTERNAL)
                }
            }
        }
        post(ApiEndpoint.RESTORE_ASSET.path) {
            serve(call, ApiEndpoint.RESTORE_ASSET, Permission.ASSETS_MANAGE, StaffAuthorizer.Access.WRITE) { caller, bytes ->
                val reason = WriteBody.parse(bytes, emptySet()).reason()
                val id = PathParams.id(call, ASSET_ID)
                when (services.store.restore(caller.actor, reason, id)) {
                    is AssetChange.Changed -> asset(id)
                    is AssetChange.Unchanged -> Reply.Refused(ApiError.NOTHING_TO_CHANGE)
                    AssetChange.Missing -> Reply.Refused(ApiError.NOT_FOUND)
                    AssetChange.Inconsistent -> Reply.Refused(ApiError.INTERNAL)
                }
            }
        }
        post(ApiEndpoint.ASSET_UPLOAD.path) {
            serve(call, ApiEndpoint.ASSET_UPLOAD, Permission.ASSETS_MANAGE, StaffAuthorizer.Access.WRITE) { _, bytes ->
                upload(bytes, PathParams.id(call, ASSET_ID))
            }
        }
        post(ApiEndpoint.ASSET_UPLOAD_COMPLETE.path) {
            serve(call, ApiEndpoint.ASSET_UPLOAD_COMPLETE, Permission.ASSETS_MANAGE, StaffAuthorizer.Access.WRITE) { caller, bytes ->
                val reason = WriteBody.parse(bytes, emptySet()).reason()
                complete(caller, reason, PathParams.id(call, ASSET_ID), PathParams.id(call, UPLOAD_ID))
            }
        }
        post(ApiEndpoint.SEARCH_ASSET_GRANTS.path) {
            serve(call, ApiEndpoint.SEARCH_ASSET_GRANTS, Permission.ASSETS_READ, StaffAuthorizer.Access.READ) { caller, bytes -> searchGrants(caller, bytes) }
        }
        post(ApiEndpoint.GRANT_ASSET.path) {
            serve(call, ApiEndpoint.GRANT_ASSET, Permission.ASSETS_MANAGE, StaffAuthorizer.Access.WRITE) { caller, bytes -> grant(caller, bytes) }
        }
        post(ApiEndpoint.REVOKE_ASSET_GRANT.path) {
            serve(call, ApiEndpoint.REVOKE_ASSET_GRANT, Permission.ASSETS_MANAGE, StaffAuthorizer.Access.WRITE) { caller, bytes ->
                val reason = WriteBody.parse(bytes, emptySet()).reason()
                when (val result = services.grants.revoke(caller.actor, reason, PathParams.id(call, GRANT_ID))) {
                    is RevokeResult.Revoked -> Reply.Ok(
                        AssetAdminJson.grant(result.grant, productSlug(result.grant.productId), services.checks.latestFor(listOf(result.grant))[result.grant.id]),
                    )
                    RevokeResult.AlreadyRevoked -> Reply.Refused(ApiError.NOTHING_TO_REVOKE)
                    RevokeResult.Missing -> Reply.Refused(ApiError.NOT_FOUND)
                }
            }
        }
        post(ApiEndpoint.SEARCH_ASSET_REVIEW_CHECKS.path) {
            serve(call, ApiEndpoint.SEARCH_ASSET_REVIEW_CHECKS, Permission.ASSETS_READ, StaffAuthorizer.Access.READ) { caller, bytes -> searchReviewChecks(caller, bytes) }
        }
    }

    private suspend fun serve(
        call: ApplicationCall,
        endpoint: ApiEndpoint,
        permission: Permission,
        access: StaffAuthorizer.Access,
        handle: suspend (StaffCaller, ByteArray) -> Reply,
    ) {
        if (!authorizer.admit(call, endpoint, access)) return
        val bytes = authorizer.body(call, endpoint, access) ?: return
        val caller = authorizer.authorize(call, endpoint, bytes, permission, access) ?: return
        try {
            when (val reply = handle(caller, bytes)) {
                is Reply.Ok -> {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondText(reply.body.toString(), ContentType.Application.Json, HttpStatusCode.OK)
                }
                is Reply.Refused -> reply.error.respond(call, reply.field)
            }
        } catch (invalid: WriteBody.Invalid) {
            invalid.error.respond(call, invalid.field)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.error("An asset call {} over the API failed for staff member {}", endpoint.name, caller.actor.discordUserId, failure)
            ApiError.INTERNAL.respond(call)
        }
    }

    private suspend fun searchAssets(caller: StaffCaller, bytes: ByteArray): Reply {
        val endpoint = ApiEndpoint.SEARCH_ASSETS
        val body = WriteBody.parse(bytes, SEARCH_ASSETS_FIELDS, reasonAllowed = false)
        val limit = limit(body, caller, endpoint) ?: return Reply.Refused(ApiError.INVALID_FIELD, LIMIT)
        val slug = body.optionalString(PRODUCT)?.let(::slug)
        val product = slug?.let { catalog.admin(it) ?: return Reply.Refused(ApiError.NOT_FOUND) }
        val before = body.optionalString(CURSOR)?.let { PathParams.id(it, CURSOR) }
        val kind = body.optionalString(KIND)?.let { enumOf<AssetKind>(it, KIND) }
        val access = body.optionalString(ACCESS)?.let { enumOf<AssetAccess>(it, ACCESS) }
        val filter = AssetFilter(product?.id, body.optionalBoolean(ARCHIVED), before, limit, kind = kind, access = access)
        val page = services.store.staffList(filter)
        recordAccess(caller, StaffAuditAction.ASSET_LIST, endpoint, listOfNotNull(
            PRODUCT.takeIf { slug != null },
            ARCHIVED.takeIf { filter.archived != null },
            KIND.takeIf { kind != null },
            ACCESS.takeIf { access != null },
        ))
        return Reply.Ok(AssetAdminJson.assetPage(page, slugs(), page.lastOrNull()?.asset?.id.takeIf { page.size == limit }))
    }

    private suspend fun create(caller: StaffCaller, bytes: ByteArray): Reply {
        val body = WriteBody.parse(bytes, CREATE_FIELDS)
        val reason = body.reason()
        val product = catalog.admin(slug(body.string(PRODUCT))) ?: return Reply.Refused(ApiError.NOT_FOUND)
        val access = enumOf<AssetAccess>(body.string(ACCESS), ACCESS)
        val marketplace = body.optionalString(UNLOCK_MARKETPLACE)?.let { enumOf<Marketplace>(it, UNLOCK_MARKETPLACE) }
        if ((access == AssetAccess.REVIEW_LOCKED) != (marketplace != null)) throw WriteBody.Invalid(ApiError.INVALID_FIELD, UNLOCK_MARKETPLACE)
        val input = AssetInput(
            productId = product.id,
            title = title(body.string(TITLE)),
            description = description(body.optionalString(DESCRIPTION) ?: ""),
            version = version(body.optionalString(VERSION) ?: ""),
            kind = enumOf<AssetKind>(body.string(KIND), KIND),
            access = access,
            unlockMarketplace = marketplace,
        )
        return asset(services.store.create(caller.actor, reason, input).id)
    }

    private suspend fun update(caller: StaffCaller, bytes: ByteArray, id: Long): Reply {
        val body = WriteBody.parse(bytes, UPDATE_FIELDS)
        val reason = body.reason()
        val patch = AssetPatch(
            title = body.optionalString(TITLE)?.let(::title),
            description = body.optionalString(DESCRIPTION)?.let(::description),
            version = body.optionalString(VERSION)?.let(::version),
            kind = body.optionalString(KIND)?.let { enumOf<AssetKind>(it, KIND) },
            access = body.optionalString(ACCESS)?.let { enumOf<AssetAccess>(it, ACCESS) },
            unlockMarketplace = body.optionalString(UNLOCK_MARKETPLACE)?.let { enumOf<Marketplace>(it, UNLOCK_MARKETPLACE) },
        )
        return when (services.store.update(caller.actor, reason, id, patch)) {
            is AssetChange.Changed -> asset(id)
            is AssetChange.Unchanged -> Reply.Refused(ApiError.NOTHING_TO_CHANGE)
            AssetChange.Missing -> Reply.Refused(ApiError.NOT_FOUND)
            AssetChange.Inconsistent -> Reply.Refused(ApiError.INVALID_FIELD, UNLOCK_MARKETPLACE)
        }
    }

    private suspend fun upload(bytes: ByteArray, id: Long): Reply {
        val body = WriteBody.parse(bytes, UPLOAD_FIELDS, reasonAllowed = false)
        val rawName = body.string(FILE_NAME)
        val name = (if (rawName.length <= MAX_RAW_NAME) FileNames.sanitize(rawName) else null) ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, FILE_NAME)
        val size = body.long(SIZE)
        if (size !in 1..services.maxBytes) throw WriteBody.Invalid(ApiError.INVALID_FIELD, SIZE)
        val sha256 = body.string(SHA256).lowercase()
        if (sha256.length != SHA256_LENGTH || !sha256.all { it in '0'..'9' || it in 'a'..'f' }) throw WriteBody.Invalid(ApiError.INVALID_FIELD, SHA256)
        val current = services.store.get(id) ?: return Reply.Refused(ApiError.NOT_FOUND)
        if (current.archived) return Reply.Refused(ApiError.ALREADY_ARCHIVED)
        val key = ObjectKeys.forAsset(id)
        val target = services.storage.uploadTarget(key, size, sha256, CONTENT_TYPE, UPLOAD_TTL) ?: return Reply.Refused(ApiError.UNAVAILABLE)
        val upload = services.store.beginUpload(id, key, name, size, sha256, CONTENT_TYPE, target.expiresAt) ?: return Reply.Refused(ApiError.NOT_FOUND)
        return Reply.Ok(AssetAdminJson.upload(upload, target))
    }

    private suspend fun complete(caller: StaffCaller, reason: Reason, assetId: Long, uploadId: Long): Reply {
        val upload = services.store.upload(uploadId)?.takeIf { it.assetId == assetId } ?: return Reply.Refused(ApiError.NOT_FOUND)
        if (upload.state != AssetUploadState.PENDING) return Reply.Refused(ApiError.NOTHING_TO_CHANGE)
        if (!upload.expiresAt.isAfter(clock.instant())) return Reply.Refused(ApiError.UPLOAD_EXPIRED)
        when (services.storage.verify(upload.objectKey, upload.sizeBytes, upload.sha256)) {
            StoredCheck.OK -> Unit
            StoredCheck.MISMATCH -> {
                services.store.failUpload(uploadId)
                return Reply.Refused(ApiError.FILE_MISMATCH)
            }
            StoredCheck.MISSING -> return Reply.Refused(ApiError.FILE_MISSING)
            StoredCheck.UNAVAILABLE -> return Reply.Refused(ApiError.UNAVAILABLE)
        }
        return when (val done = services.store.completeUpload(caller.actor, reason, uploadId)) {
            is UploadCompletion.Completed -> asset(done.asset.id)
            UploadCompletion.Missing -> Reply.Refused(ApiError.NOT_FOUND)
            UploadCompletion.NotPending -> Reply.Refused(ApiError.NOTHING_TO_CHANGE)
            UploadCompletion.Expired -> Reply.Refused(ApiError.UPLOAD_EXPIRED)
        }
    }

    private suspend fun searchGrants(caller: StaffCaller, bytes: ByteArray): Reply {
        val endpoint = ApiEndpoint.SEARCH_ASSET_GRANTS
        val body = WriteBody.parse(bytes, SEARCH_GRANTS_FIELDS, reasonAllowed = false)
        val limit = limit(body, caller, endpoint) ?: return Reply.Refused(ApiError.INVALID_FIELD, LIMIT)
        val member = body.optionalString(USER_ID)?.let { PathParams.id(it, USER_ID) }
        val slug = body.optionalString(PRODUCT)?.let(::slug)
        val product = slug?.let { catalog.admin(it) ?: return Reply.Refused(ApiError.NOT_FOUND) }
        val asset = body.optionalString(ASSET)?.let { PathParams.id(it, ASSET) }
        val revoked = body.optionalBoolean(INCLUDE_REVOKED)
        val before = body.optionalString(CURSOR)?.let { PathParams.id(it, CURSOR) }
        val page = services.grants.search(GrantFilter(member, product?.id, asset, revoked ?: false, before, limit))
        val kinds = listOfNotNull(
            USER_ID.takeIf { member != null },
            PRODUCT.takeIf { slug != null },
            ASSET.takeIf { asset != null },
            INCLUDE_REVOKED.takeIf { revoked != null },
        )
        recordAccess(caller, StaffAuditAction.ASSET_GRANT_LIST, endpoint, kinds)
        return Reply.Ok(AssetAdminJson.grantPage(page, slugs(), services.checks.latestFor(page), page.lastOrNull()?.id.takeIf { page.size == limit }))
    }

    private suspend fun searchReviewChecks(caller: StaffCaller, bytes: ByteArray): Reply {
        val endpoint = ApiEndpoint.SEARCH_ASSET_REVIEW_CHECKS
        val body = WriteBody.parse(bytes, SEARCH_CHECKS_FIELDS, reasonAllowed = false)
        val limit = limit(body, caller, endpoint) ?: return Reply.Refused(ApiError.INVALID_FIELD, LIMIT)
        val member = body.optionalString(USER_ID)?.let { PathParams.id(it, USER_ID) }
        val slug = body.optionalString(PRODUCT)?.let(::slug)
        val product = slug?.let { catalog.admin(it) ?: return Reply.Refused(ApiError.NOT_FOUND) }
        val before = body.optionalString(CURSOR)?.let { PathParams.id(it, CURSOR) }
        val page = services.checks.search(ReviewCheckFilter(member, product?.id, before, limit))
        recordAccess(
            caller,
            StaffAuditAction.ASSET_REVIEW_CHECK_LIST,
            endpoint,
            listOfNotNull(USER_ID.takeIf { member != null }, PRODUCT.takeIf { slug != null }),
        )
        return Reply.Ok(AssetAdminJson.reviewCheckPage(page.map { it.second }, slugs(), page.lastOrNull()?.first.takeIf { page.size == limit }))
    }

    private suspend fun grant(caller: StaffCaller, bytes: ByteArray): Reply {
        val body = WriteBody.parse(bytes, GRANT_FIELDS)
        val reason = body.reason()
        val member = PathParams.id(body.string(USER_ID), USER_ID)
        val product = catalog.admin(slug(body.string(PRODUCT))) ?: return Reply.Refused(ApiError.NOT_FOUND)
        val asset = body.optionalString(ASSET)?.let { PathParams.id(it, ASSET) }
        return when (val result = services.grants.grantStaff(caller.actor, reason, member, product.id, asset)) {
            is GrantResult.Granted -> Reply.Ok(AssetAdminJson.grant(result.grant, product.slug, services.checks.latestFor(listOf(result.grant))[result.grant.id]))
            GrantResult.AlreadyGranted -> Reply.Refused(ApiError.ALREADY_GRANTING)
            GrantResult.AssetMismatch -> Reply.Refused(ApiError.INVALID_FIELD, ASSET)
            GrantResult.ProductMissing -> Reply.Refused(ApiError.NOT_FOUND)
        }
    }

    private suspend fun asset(id: Long): Reply {
        val found: StaffAsset = services.store.staffList(AssetFilter(assetId = id, limit = 1)).singleOrNull() ?: return Reply.Refused(ApiError.NOT_FOUND)
        return Reply.Ok(AssetAdminJson.asset(found, productSlug(found.asset.productId)))
    }

    private suspend fun slugs(): Map<Long, String> = catalog.adminList().associate { it.id to it.slug }

    private suspend fun productSlug(productId: Long): String = checkNotNull(slugs()[productId]) { "Product $productId is missing" }

    /** The page size, or null after a limit over the maximum was audited as denied; a limit below 1 or not a number is invalid. */
    private suspend fun limit(body: WriteBody, caller: StaffCaller, endpoint: ApiEndpoint): Int? {
        val limit = body.optionalInt(LIMIT) ?: DEFAULT_LIMIT
        if (limit > MAX_LIMIT) {
            rejections.readDenied(endpoint.path, caller.actor.discordUserId, "limit_exceeded")
            return null
        }
        if (limit < 1) throw WriteBody.Invalid(ApiError.INVALID_FIELD, LIMIT)
        return limit
    }

    /** A failing trail is logged and does not refuse the read, the contract of [StaffAuditTrail]. */
    private suspend fun recordAccess(caller: StaffCaller, action: StaffAuditAction, endpoint: ApiEndpoint, kinds: List<String>) {
        try {
            trail.record(
                StaffAuditEvent.of(
                    clock.instant(), caller.actor.discordUserId, caller.roleIds, action, StaffAuditOutcome.SUCCEEDED, endpoint.path, detail = kinds.joinToString(","),
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("The staff access {} by {} could not be recorded", action.key, caller.actor.discordUserId, failure)
        }
    }

    private fun slug(raw: String): String = when (val checked = ProductRules.slug(raw.trim())) {
        is Validation.Valid -> checked.value
        is Validation.Invalid -> throw WriteBody.Invalid(ApiError.INVALID_FIELD, PRODUCT)
    }

    private fun title(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty() || text.length > AssetInput.MAX_TITLE || text.any { it.isISOControl() }) throw WriteBody.Invalid(ApiError.INVALID_FIELD, TITLE)
        return text
    }

    private fun description(raw: String): String {
        if (raw.length > AssetInput.MAX_DESCRIPTION) throw WriteBody.Invalid(ApiError.INVALID_FIELD, DESCRIPTION)
        return raw
    }

    private fun version(raw: String): String {
        val text = raw.trim()
        if (text.length > AssetInput.MAX_VERSION || text.any { it.isISOControl() }) throw WriteBody.Invalid(ApiError.INVALID_FIELD, VERSION)
        return text
    }

    private inline fun <reified E : Enum<E>> enumOf(raw: String, field: String): E =
        enumValues<E>().firstOrNull { it.name == raw } ?: throw WriteBody.Invalid(ApiError.INVALID_FIELD, field)

    internal companion object {
        private const val ASSET_ID = "assetId"
        private const val UPLOAD_ID = "uploadId"
        private const val GRANT_ID = "grantId"
        private const val PRODUCT = "product"
        private const val TITLE = "title"
        private const val DESCRIPTION = "description"
        private const val VERSION = "version"
        private const val KIND = "kind"
        private const val ACCESS = "access"
        private const val UNLOCK_MARKETPLACE = "unlockMarketplace"
        private const val ARCHIVED = "archived"
        private const val LIMIT = "limit"
        private const val CURSOR = "cursor"
        private const val FILE_NAME = "fileName"
        private const val SIZE = "size"
        private const val SHA256 = "sha256"
        private const val USER_ID = "userId"
        private const val ASSET = "asset"
        private const val INCLUDE_REVOKED = "includeRevoked"
        private const val DEFAULT_LIMIT = 20
        private const val MAX_LIMIT = 50
        private const val MAX_RAW_NAME = 256
        private const val SHA256_LENGTH = 64
        private const val CONTENT_TYPE = "application/octet-stream"
        private val UPLOAD_TTL: Duration = Duration.ofMinutes(15)

        /** The body fields each route reads, without the reason; the contract test holds the spec to them. */
        val SEARCH_ASSETS_FIELDS = setOf(PRODUCT, ARCHIVED, KIND, ACCESS, LIMIT, CURSOR)
        val CREATE_FIELDS = setOf(PRODUCT, TITLE, DESCRIPTION, VERSION, KIND, ACCESS, UNLOCK_MARKETPLACE)
        val UPDATE_FIELDS = setOf(TITLE, DESCRIPTION, VERSION, KIND, ACCESS, UNLOCK_MARKETPLACE)
        val UPLOAD_FIELDS = setOf(FILE_NAME, SIZE, SHA256)
        val SEARCH_GRANTS_FIELDS = setOf(USER_ID, PRODUCT, ASSET, INCLUDE_REVOKED, LIMIT, CURSOR)
        val GRANT_FIELDS = setOf(USER_ID, PRODUCT, ASSET)
        val SEARCH_CHECKS_FIELDS = setOf(USER_ID, PRODUCT, LIMIT, CURSOR)
    }
}
