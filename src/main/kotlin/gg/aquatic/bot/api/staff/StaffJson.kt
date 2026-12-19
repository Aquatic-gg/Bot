package gg.aquatic.bot.api.staff

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditEntry
import gg.aquatic.bot.audit.AuditSlice
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.changedKeys
import gg.aquatic.bot.discord.ModerationResult
import gg.aquatic.bot.license.License
import gg.aquatic.bot.lookup.ActivePunishmentRow
import gg.aquatic.bot.lookup.LicenseDetail
import gg.aquatic.bot.lookup.LicenseRow
import gg.aquatic.bot.lookup.MemberMatch
import gg.aquatic.bot.lookup.Page
import gg.aquatic.bot.lookup.PunishmentHistory
import gg.aquatic.bot.lookup.SubuserRow
import gg.aquatic.bot.lookup.UserProfile
import gg.aquatic.bot.punishment.Punishment
import gg.aquatic.bot.ticket.TicketPage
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

    fun punishmentHistory(history: PunishmentHistory): JsonObject = JsonObject(
        linkedMapOf(
            "userId" to id(history.userId),
            "punishments" to JsonArray(history.entries.map(::past)),
            "older" to JsonPrimitive(history.older),
        ),
    )

    /** A punishment just imposed or lifted; [discord] is the timeout Discord was asked for, null when it was not involved. */
    fun punished(punishment: Punishment, subusers: Int, discord: ModerationResult?): JsonObject = JsonObject(
        linkedMapOf(
            "punishment" to JsonObject(
                linkedMapOf(
                    "id" to id(punishment.id),
                    "type" to JsonPrimitive(punishment.type.name),
                    "productId" to (punishment.productId?.let(::id) ?: JsonNull),
                    "createdAt" to JsonPrimitive(punishment.createdAt.toString()),
                    "expiresAt" to instant(punishment.expiresAt),
                    "endedAt" to instant(punishment.endedAt),
                    "endKind" to (punishment.endKind?.let { JsonPrimitive(it.name) } ?: JsonNull),
                ),
            ),
            "subusers" to JsonPrimitive(subusers),
            "discord" to when (discord) {
                null -> JsonNull
                ModerationResult.Applied -> JsonObject(linkedMapOf("applied" to JsonPrimitive(true), "problem" to JsonNull))
                is ModerationResult.Denied -> JsonObject(linkedMapOf("applied" to JsonPrimitive(false), "problem" to JsonPrimitive(discord.reason)))
            },
        ),
    )

    fun paymentAdded(punishmentId: Long): JsonObject =
        JsonObject(linkedMapOf("punishmentId" to id(punishmentId), "paymentAdded" to JsonPrimitive(true)))

    /**
     * One page of the staff ticket queue: ids, state, product, times, the opener and the claimer by id and display name, and
     * the link to the ticket's channel. No message, transcript, attachment or log link is ever read into it.
     */
    fun ticketPage(page: TicketPage, guildId: Long): JsonObject = JsonObject(
        linkedMapOf(
            "tickets" to JsonArray(page.tickets.map { ticketRow(it, guildId) }),
            "nextBefore" to (page.nextBefore?.let(::id) ?: JsonNull),
        ),
    )

    private fun ticketRow(entry: TicketPage.Entry, guildId: Long): JsonObject = JsonObject(
        linkedMapOf(
            "id" to id(entry.id),
            "opener" to ticketMember(entry.opener),
            "categoryId" to (entry.categoryId?.let(::id) ?: JsonNull),
            "product" to product(entry.product),
            "state" to JsonPrimitive(entry.state.name.lowercase()),
            "assignee" to (entry.assignee?.let(::ticketMember) ?: JsonNull),
            "openedAt" to instant(entry.openedAt),
            "lastActivityAt" to instant(entry.lastActivityAt),
            "channelUrl" to (entry.threadId?.let { JsonPrimitive("https://discord.com/channels/$guildId/$it") } ?: JsonNull),
        ),
    )

    private fun ticketMember(member: TicketPage.Member): JsonObject = JsonObject(
        linkedMapOf(
            "userId" to (member.userId?.let(::id) ?: JsonNull),
            "displayName" to (member.displayName?.let(::JsonPrimitive) ?: JsonNull),
        ),
    )

    /**
     * One page of the audit trail with exactly what `/audit` shows of each entry (time, actor, action, reason, the names of
     * the changed keys) plus the target's public identity. Snapshot values, the affected subject and subject ids are never
     * read here.
     */
    fun auditSlice(slice: AuditSlice): JsonObject = JsonObject(
        linkedMapOf(
            "entries" to JsonArray(slice.entries.map { auditRow(it, slice) }),
            "nextBefore" to (slice.nextBefore?.let(::id) ?: JsonNull),
        ),
    )

    fun licensePage(page: Page<LicenseRow>): JsonObject = JsonObject(
        linkedMapOf(
            "licenses" to JsonArray(
                page.rows.map {
                    JsonObject(
                        linkedMapOf(
                            "licenseId" to id(it.licenseId),
                            "holderId" to (it.holderId?.let(::id) ?: JsonNull),
                            "product" to product(it.product),
                            "source" to JsonPrimitive(it.source.name),
                            "status" to JsonPrimitive(it.status.name),
                            "state" to JsonPrimitive(it.state.name.lowercase()),
                            "staffSuspended" to JsonPrimitive(it.staffSuspended),
                            "expiresAt" to instant(it.expiresAt),
                            "openSubusers" to JsonPrimitive(it.openSubusers),
                        ),
                    )
                },
            ),
            "nextCursor" to next(page),
        ),
    )

    fun subuserPage(page: Page<SubuserRow>): JsonObject = JsonObject(
        linkedMapOf(
            "grants" to JsonArray(
                page.rows.map {
                    JsonObject(
                        linkedMapOf(
                            "grantId" to id(it.grantId),
                            "licenseId" to id(it.licenseId),
                            "product" to product(it.product),
                            "holderId" to (it.holderId?.let(::id) ?: JsonNull),
                            "granteeId" to id(it.granteeId),
                            "status" to JsonPrimitive(it.status.name),
                            "since" to JsonPrimitive(it.since.toString()),
                        ),
                    )
                },
            ),
            "nextBefore" to next(page),
        ),
    )

    fun activePunishmentPage(page: Page<ActivePunishmentRow>): JsonObject = JsonObject(
        linkedMapOf(
            "punishments" to JsonArray(
                page.rows.map {
                    JsonObject(
                        linkedMapOf(
                            "id" to id(it.id),
                            "type" to JsonPrimitive(it.type.name),
                            "memberId" to (it.memberId?.let(::id) ?: JsonNull),
                            "product" to (it.product?.let(::product) ?: JsonNull),
                            "reason" to (it.reason?.let(::JsonPrimitive) ?: JsonNull),
                            "issuer" to actor(it.issuer),
                            "createdAt" to JsonPrimitive(it.createdAt.toString()),
                            "expiresAt" to instant(it.expiresAt),
                        ),
                    )
                },
            ),
            "nextBefore" to next(page),
        ),
    )

    fun memberMatches(matches: List<MemberMatch>): JsonObject = JsonObject(
        linkedMapOf(
            "members" to JsonArray(
                matches.map {
                    JsonObject(
                        linkedMapOf(
                            "id" to id(it.id),
                            "name" to (it.name?.let(::JsonPrimitive) ?: JsonNull),
                            "avatarUrl" to (it.avatarUrl?.let(::JsonPrimitive) ?: JsonNull),
                            "lastActivityAt" to instant(it.lastActivityAt),
                        ),
                    )
                },
            ),
        ),
    )

    private fun next(page: Page<*>): JsonElement = page.next?.let(::JsonPrimitive) ?: JsonNull

    private fun actor(actor: Actor?): JsonElement = when (actor) {
        is Actor.Staff -> JsonObject(linkedMapOf("kind" to JsonPrimitive("staff"), "userId" to id(actor.discordUserId)))
        is Actor.System -> JsonObject(linkedMapOf("kind" to JsonPrimitive("system"), "source" to JsonPrimitive(actor.source)))
        null -> JsonNull
    }

    private fun auditRow(entry: AuditEntry, slice: AuditSlice): JsonObject = JsonObject(
        linkedMapOf(
            "id" to id(entry.id),
            "occurredAt" to JsonPrimitive(entry.occurredAt.toInstant().toString()),
            "actor" to actor(entry.actor),
            "action" to JsonPrimitive(entry.action.value),
            "reason" to JsonPrimitive(entry.reason),
            "changedKeys" to JsonArray(entry.changedKeys().map(::JsonPrimitive)),
            "target" to auditTarget(entry.target, slice),
        ),
    )

    private fun auditTarget(target: AuditTarget, slice: AuditSlice): JsonObject {
        val kind = JsonPrimitive(target.kind.name)
        return JsonObject(
            when (target.kind) {
                AuditTargetKind.PRODUCT -> linkedMapOf(
                    "kind" to kind,
                    "productId" to id(target.id),
                    "slug" to (slice.productSlugs[target.id]?.let(::JsonPrimitive) ?: JsonNull),
                )
                AuditTargetKind.LICENSE -> linkedMapOf("kind" to kind, "licenseId" to id(target.id))
                AuditTargetKind.USER -> linkedMapOf("kind" to kind, "userId" to (slice.targetUsers[target.id]?.let(::id) ?: JsonNull))
                AuditTargetKind.ACCESS -> linkedMapOf("kind" to kind)
                AuditTargetKind.REVIEW -> linkedMapOf("kind" to kind, "reviewId" to id(target.id))
                AuditTargetKind.ASSET -> linkedMapOf("kind" to kind, "assetId" to id(target.id))
            },
        )
    }

    private fun past(past: PunishmentHistory.Past): JsonObject = JsonObject(
        linkedMapOf(
            "id" to id(past.id),
            "type" to JsonPrimitive(past.type.name),
            "product" to (past.product?.let(::product) ?: JsonNull),
            "createdAt" to JsonPrimitive(past.createdAt.toString()),
            "expiresAt" to instant(past.expiresAt),
            "endedAt" to instant(past.endedAt),
            "endKind" to (past.endKind?.let { JsonPrimitive(it.name) } ?: JsonNull),
        ),
    )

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
