package gg.aquatic.bot.product

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.license.LicenseTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.javatime.CurrentTimestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert
import org.postgresql.util.PSQLException
import org.slf4j.LoggerFactory

/**
 * Every product write: it locks the product row, changes it and records who did what and why in the same transaction.
 * Input must come from [ProductRules]. A refused write changes and audits nothing. A role a product gives up is
 * recorded as retired in the same transaction, so the bot still takes it from its holders if the follow-up is lost;
 * the changed role is also passed to [roleListener] once the write has committed.
 */
class ProductService(
    private val audited: AuditedTransactions,
    private val roleListener: ProductRoleListener = ProductRoleListener.None,
    private val changeListener: ProductChangeListener = ProductChangeListener.None,
) {
    private val logger = LoggerFactory.getLogger(ProductService::class.java)

    suspend fun create(actor: Actor, reason: Reason, input: ProductInput): ProductResult<Product> =
        write(actor, reason) { scope ->
            val id = guarded(Written(input.slug, input.discordRoleId, input.pingRoleId, input.githubRepo)) {
                ProductTable.insert {
                    it[slug] = input.slug
                    it[name] = input.name
                    it[discordRoleId] = input.discordRoleId
                    it[ticketCategoryId] = input.ticketCategoryId
                    it[versionSource] = input.versionSource
                    it[supportedVersions] = input.supportedVersions
                    it[bstatsPluginId] = input.bstatsPluginId
                    it[githubRepo] = input.githubRepo
                    it[pingRoleId] = input.pingRoleId
                    it[status] = ProductStatus.ACTIVE.name
                }[ProductTable.id]
            }
            input.discordRoleId?.let { ProductQueries.forgetRetired(this, it) }
            val created = ProductQueries.load(this, ProductTable.id eq id).single()
            scope.record(CREATE, target(id), after = Snapshot(created.fields()))
            created
        }

    suspend fun update(actor: Actor, reason: Reason, slug: String, patch: ProductPatch): ProductResult<Product> =
        write(actor, reason) { scope ->
            val row = lock(slug)
            val id = row[ProductTable.id]
            val before = row.fields()
            val after = before + patchFields(patch)
            val newSlug = checkNotNull(after["slug"])
            val newName = checkNotNull(after["name"])
            val changed = after.filter { (key, value) -> before[key] != value }
            if (changed.isEmpty()) reject(ProductError.NothingToChange)
            if ("slug" in changed && hasLicenses(id)) reject(ProductError.SlugLocked(slug))
            val written = Written(
                newSlug,
                (patch.discordRoleId as? Change.To)?.value,
                (patch.pingRoleId as? Change.To)?.value,
                (patch.githubRepo as? Change.To)?.value,
            )
            guarded(written) {
                ProductTable.update({ ProductTable.id eq id }) {
                    it[ProductTable.slug] = newSlug
                    it[name] = newName
                    it[discordRoleId] = after["role"]?.toLong()
                    it[ticketCategoryId] = after["category"]?.toLong()
                    it[versionSource] = after["version_source"]
                    it[supportedVersions] = after["supported_versions"]
                    it[bstatsPluginId] = after["bstats"]?.toInt()
                    it[githubRepo] = after["github_repo"]
                    it[pingRoleId] = after["ping_role"]?.toLong()
                    it[updatedAt] = CurrentTimestampWithTimeZone
                }
            }
            scope.record(UPDATE, target(id), Snapshot(before.filterKeys { it in changed }), Snapshot(changed))
            if ("role" in changed) {
                val oldRole = before["role"]?.toLong()
                if (oldRole != null) RetiredRoleTable.insertIgnore { it[roleId] = oldRole }
                after["role"]?.toLong()?.let { ProductQueries.forgetRetired(this, it) }
                scope.afterCommit { roleListener.roleChanged(id, oldRole) }
            }
            ProductQueries.load(this, ProductTable.id eq id).single()
        }

    /** Archiving keeps the row and its slug; the product leaves the public catalog. */
    suspend fun archive(actor: Actor, reason: Reason, slug: String): ProductResult<Product> =
        write(actor, reason) { scope ->
            val row = lock(slug)
            val id = row[ProductTable.id]
            if (row[ProductTable.status] == ProductStatus.ARCHIVED.name) reject(ProductError.AlreadyArchived(slug))
            ProductTable.update({ ProductTable.id eq id }) {
                it[status] = ProductStatus.ARCHIVED.name
                it[updatedAt] = CurrentTimestampWithTimeZone
            }
            scope.record(
                ARCHIVE,
                target(id),
                Snapshot(mapOf("status" to row[ProductTable.status])),
                Snapshot(mapOf("status" to ProductStatus.ARCHIVED.name)),
            )
            ProductQueries.load(this, ProductTable.id eq id).single()
        }

    /** Adds the listing for its marketplace or replaces the one there. */
    suspend fun setListing(actor: Actor, reason: Reason, slug: String, input: ListingInput): ProductResult<Product> =
        write(actor, reason) { scope ->
            val id = lock(slug)[ProductTable.id]
            val listing = input.listing
            val before = existingListing(id, listing.marketplace)?.fields()
            val after = listing.fields()
            if (before == after) reject(ProductError.NothingToChange)
            ProductListingTable.upsert(ProductListingTable.productId, ProductListingTable.marketplace) {
                it[productId] = id
                it[marketplace] = listing.marketplace.name
                it[url] = listing.url
                it[priceMinor] = listing.priceMinor
                it[currency] = listing.currency.name
            }
            touch(id)
            scope.record(LISTING_SET, target(id), before?.let(::Snapshot), Snapshot(after))
            ProductQueries.load(this, ProductTable.id eq id).single()
        }

    suspend fun removeListing(actor: Actor, reason: Reason, slug: String, marketplace: Marketplace): ProductResult<Product> =
        write(actor, reason) { scope ->
            val id = lock(slug)[ProductTable.id]
            val existing = existingListing(id, marketplace) ?: reject(ProductError.ListingMissing(slug, marketplace))
            ProductListingTable.deleteWhere {
                (productId eq id) and (ProductListingTable.marketplace eq marketplace.name)
            }
            touch(id)
            scope.record(LISTING_REMOVE, target(id), Snapshot(existing.fields()))
            ProductQueries.load(this, ProductTable.id eq id).single()
        }

    private suspend fun <T> write(actor: Actor, reason: Reason, block: JdbcTransaction.(AuditScope) -> T): ProductResult<T> =
        try {
            ProductResult.Ok(audited.write(actor, reason) { scope -> scope.tx.block(scope) }).also { announceChange() }
        } catch (refusal: Refusal) {
            ProductResult.Rejected(refusal.error)
        }

    private fun announceChange() {
        try {
            changeListener.changed()
        } catch (e: Exception) {
            logger.warn("A product change listener failed after the write committed", e)
        }
    }

    private fun JdbcTransaction.lock(slug: String): ResultRow =
        ProductTable.selectAll().where { ProductTable.slug eq slug }.forUpdate().singleOrNull()
            ?: reject(ProductError.NotFound(slug))

    /**
     * Read under the product row lock: a concurrent license insert holds a key-share lock on that row, so the rename
     * waits for its commit and then sees the license.
     */
    private fun hasLicenses(productId: Long): Boolean =
        !LicenseTable.selectAll().where { LicenseTable.productId eq productId }.limit(1).empty()

    private fun JdbcTransaction.existingListing(productId: Long, marketplace: Marketplace): Listing? =
        with(ProductQueries) {
            ProductListingTable.selectAll()
                .where { (ProductListingTable.productId eq productId) and (ProductListingTable.marketplace eq marketplace.name) }
                .singleOrNull()?.toListing()
        }

    private fun touch(id: Long) {
        ProductTable.update({ ProductTable.id eq id }) { it[updatedAt] = CurrentTimestampWithTimeZone }
    }

    /**
     * Maps a unique-key or role-sharing violation to the field that caused it; any other failure propagates and rolls
     * back. The role-sharing trigger names the offending role id, which tells the product role from the ping role.
     */
    private fun <T> guarded(written: Written, statement: () -> T): T = try {
        statement()
    } catch (failure: ExposedSQLException) {
        val inUse = generateSequence<Throwable>(failure) { it.cause }.mapNotNull { it.message }.firstOrNull { ROLE_IN_USE in it }
        if (inUse != null) {
            if (written.pingRoleId != null && "role ${written.pingRoleId} " in inUse) reject(ProductError.PingRoleTaken(written.pingRoleId))
            if (written.discordRoleId != null) reject(ProductError.RoleTaken(written.discordRoleId))
        }
        val constraint = (failure.cause as? PSQLException)?.serverErrorMessage?.constraint
        // An edit that sets only one of the pair equal to the stored other one gets past the rules and the triggers.
        if (failure.sqlState == CHECK_VIOLATION && constraint == PING_ROLE_DISTINCT && written.pingRoleId != null) {
            reject(ProductError.PingRoleTaken(written.pingRoleId))
        }
        if (failure.sqlState != UNIQUE_VIOLATION) throw failure
        reject(
            when {
                constraint == ProductTable.ROLE_INDEX && written.discordRoleId != null -> ProductError.RoleTaken(written.discordRoleId)
                constraint == ProductTable.PING_ROLE_INDEX && written.pingRoleId != null -> ProductError.PingRoleTaken(written.pingRoleId)
                constraint == ProductTable.GITHUB_REPO_INDEX && written.githubRepo != null -> ProductError.GithubRepoTaken(written.githubRepo)
                else -> ProductError.SlugTaken(written.slug)
            },
        )
    }

    /** The fields of a write a violation can be blamed on; only the ones the write sets are given. */
    private class Written(val slug: String, val discordRoleId: Long?, val pingRoleId: Long?, val githubRepo: String?)

    private fun reject(error: ProductError): Nothing = throw Refusal(error)

    private fun target(id: Long) = AuditTarget(AuditTargetKind.PRODUCT, id)

    private fun ResultRow.fields(): Map<String, String?> = mapOf(
        "slug" to this[ProductTable.slug],
        "name" to this[ProductTable.name],
        "role" to this[ProductTable.discordRoleId]?.toString(),
        "category" to this[ProductTable.ticketCategoryId]?.toString(),
        "version_source" to this[ProductTable.versionSource],
        "supported_versions" to this[ProductTable.supportedVersions],
        "bstats" to this[ProductTable.bstatsPluginId]?.toString(),
        "github_repo" to this[ProductTable.githubRepo],
        "ping_role" to this[ProductTable.pingRoleId]?.toString(),
        "status" to this[ProductTable.status],
    )

    private fun Product.fields(): Map<String, String?> = mapOf(
        "slug" to slug,
        "name" to name,
        "role" to discordRoleId?.toString(),
        "category" to ticketCategoryId?.toString(),
        "version_source" to versionSource,
        "supported_versions" to supportedVersions,
        "bstats" to bstatsPluginId?.toString(),
        "github_repo" to githubRepo,
        "ping_role" to pingRoleId?.toString(),
        "status" to status.name,
    )

    private fun Listing.fields(): Map<String, String?> = mapOf(
        "marketplace" to marketplace.name,
        "url" to url,
        "price_minor" to priceMinor.toString(),
        "currency" to currency.name,
    )

    private fun patchFields(patch: ProductPatch): Map<String, String?> = buildMap {
        patch.newSlug?.let { put("slug", it) }
        patch.name?.let { put("name", it) }
        (patch.discordRoleId as? Change.To)?.let { put("role", it.value?.toString()) }
        (patch.ticketCategoryId as? Change.To)?.let { put("category", it.value?.toString()) }
        (patch.versionSource as? Change.To)?.let { put("version_source", it.value) }
        (patch.supportedVersions as? Change.To)?.let { put("supported_versions", it.value) }
        (patch.bstatsPluginId as? Change.To)?.let { put("bstats", it.value?.toString()) }
        (patch.githubRepo as? Change.To)?.let { put("github_repo", it.value) }
        (patch.pingRoleId as? Change.To)?.let { put("ping_role", it.value?.toString()) }
    }

    private class Refusal(val error: ProductError) : RuntimeException(error.toString(), null, false, false)

    private companion object {
        const val UNIQUE_VIOLATION = "23505"
        const val CHECK_VIOLATION = "23514"
        const val PING_ROLE_DISTINCT = "products_ping_role_distinct"
        const val ROLE_IN_USE = "role_in_use"
        val CREATE = AuditAction("product.create")
        val UPDATE = AuditAction("product.update")
        val ARCHIVE = AuditAction("product.archive")
        val LISTING_SET = AuditAction("product.listing_set")
        val LISTING_REMOVE = AuditAction("product.listing_remove")
    }
}
