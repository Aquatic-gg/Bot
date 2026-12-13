package gg.aquatic.bot.api.staff

import gg.aquatic.bot.license.License
import gg.aquatic.bot.lookup.LicenseDetail
import gg.aquatic.bot.lookup.UserProfile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * The wire shape of the staff lookup and license answers. It is built from [UserProfile], [LicenseDetail] and the license
 * write results only, so nothing the staff commands do not show can appear. Discord ids are strings because a snowflake
 * exceeds the integers of JavaScript; instants are ISO-8601 in UTC.
 */
object StaffJson {
    fun profile(profile: UserProfile): JsonObject = JsonObject(
        linkedMapOf(
            "userId" to id(profile.userId),
            "licenses" to JsonArray(profile.licenses.map(::held)),
            "shared" to JsonArray(profile.shared.map(::grant)),
            "received" to JsonArray(profile.received.map(::grant)),
            "punishments" to JsonArray(profile.punishments.map(::punishment)),
            "tickets" to JsonArray(profile.tickets.map(::ticket)),
        ),
    )

    fun detail(detail: LicenseDetail): JsonObject = JsonObject(
        linkedMapOf(
            "holderId" to id(detail.holderId),
            "license" to held(detail.license),
            "grants" to JsonArray(detail.grants.map(::grant)),
        ),
    )

    /** A license just granted, with the [product] it is for. */
    fun granted(license: License, product: UserProfile.ProductRef): JsonObject = JsonObject(
        linkedMapOf(
            "license" to JsonObject(
                licenseFields(license.id, product, license.source.name, license.status.name, license.staffSuspended, license.expiresAt),
            ),
        ),
    )

    fun revoked(licenses: Int, subusersEnded: Int): JsonObject =
        JsonObject(linkedMapOf("licensesRevoked" to JsonPrimitive(licenses), "subusersEnded" to JsonPrimitive(subusersEnded)))

    fun extended(licenseId: Long, expiresAt: Instant): JsonObject =
        JsonObject(linkedMapOf("licenseId" to id(licenseId), "expiresAt" to JsonPrimitive(expiresAt.toString())))

    fun removed(hadAccess: Boolean): JsonObject = JsonObject(linkedMapOf("hadAccess" to JsonPrimitive(hadAccess)))

    private fun held(held: UserProfile.Held): JsonObject = JsonObject(
        licenseFields(held.licenseId, held.product, held.source.name, held.status.name, held.staffSuspended, held.expiresAt) +
            ("granting" to JsonPrimitive(held.granting)),
    )

    private fun licenseFields(
        licenseId: Long,
        product: UserProfile.ProductRef,
        source: String,
        status: String,
        staffSuspended: Boolean,
        expiresAt: Instant?,
    ): Map<String, JsonElement> = linkedMapOf(
        "licenseId" to id(licenseId),
        "product" to product(product),
        "source" to JsonPrimitive(source),
        "status" to JsonPrimitive(status),
        "staffSuspended" to JsonPrimitive(staffSuspended),
        "expiresAt" to instant(expiresAt),
    )

    private fun grant(grant: UserProfile.Grant): JsonObject = JsonObject(
        linkedMapOf(
            "licenseId" to id(grant.licenseId),
            "product" to product(grant.product),
            "memberId" to id(grant.memberId),
            "status" to JsonPrimitive(grant.status.name),
            "since" to JsonPrimitive(grant.since.toString()),
        ),
    )

    private fun punishment(punished: UserProfile.Punished): JsonObject = JsonObject(
        linkedMapOf(
            "id" to id(punished.id),
            "type" to JsonPrimitive(punished.type.name),
            "product" to (punished.product?.let(::product) ?: JsonNull),
            "createdAt" to JsonPrimitive(punished.createdAt.toString()),
            "expiresAt" to instant(punished.expiresAt),
        ),
    )

    private fun ticket(opened: UserProfile.Opened): JsonObject = JsonObject(
        linkedMapOf(
            "id" to id(opened.id),
            "product" to product(opened.product),
            "status" to JsonPrimitive(opened.status.name),
            "priority" to JsonPrimitive(opened.priority.name),
            "openedAt" to JsonPrimitive(opened.openedAt.toString()),
            "closedAt" to instant(opened.closedAt),
            "threadId" to (opened.threadId?.let(::id) ?: JsonNull),
        ),
    )

    private fun product(product: UserProfile.ProductRef): JsonObject = JsonObject(
        linkedMapOf("id" to id(product.id), "slug" to JsonPrimitive(product.slug), "name" to JsonPrimitive(product.name)),
    )

    private fun id(value: Long): JsonPrimitive = JsonPrimitive(value.toString())

    private fun instant(value: Instant?): JsonElement = value?.let { JsonPrimitive(it.toString()) } ?: JsonNull
}
