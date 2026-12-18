package gg.aquatic.bot.reviews.importing

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.AuditedTransactions
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.product.ProductCatalog
import gg.aquatic.bot.reviews.ReviewState
import gg.aquatic.bot.reviews.store.ReviewStore
import java.time.Clock

/** Stores staff-uploaded reviews: every row is checked first, then all rows commit together with one audit entry per new review. */
class ReviewImporter(
    private val audited: AuditedTransactions,
    private val store: ReviewStore,
    private val catalog: ProductCatalog,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun import(actor: Actor.Staff, batch: ImportBatch): ReviewImportResult {
        val products = catalog.adminList().associate { it.slug to it.id }
        val reviews = when (val checked = ImportValidator(products, clock).validate(batch.rows)) {
            is ValidatedRows.Invalid -> return ReviewImportResult.InvalidRows(checked.problems)
            is ValidatedRows.Valid -> checked.reviews
        }
        val rows = audited.write(actor, batch.reason) { scope ->
            val results = reviews.mapIndexed { index, review ->
                val created = store.insertImported(scope, review)
                if (created != null) {
                    scope.record(
                        IMPORT,
                        AuditTarget(AuditTargetKind.REVIEW, created),
                        after = Snapshot(mapOf("origin" to "IMPORTED", "state" to ReviewState.VISIBLE.name)),
                    )
                    ReviewImportResult.Row(index + 1, ReviewImportResult.Status.CREATED, created)
                } else {
                    val stored = checkNotNull(store.findByHash(scope, review.hash)) { "An import hash conflicted with no stored review" }
                    val status = if (stored.state == ReviewState.DELETED) ReviewImportResult.Status.DELETED else ReviewImportResult.Status.EXISTING
                    ReviewImportResult.Row(index + 1, status, stored.id)
                }
            }
            if (results.none { it.status == ReviewImportResult.Status.CREATED }) scope.noChange()
            results
        }
        return ReviewImportResult.Imported(rows)
    }

    private companion object {
        val IMPORT = AuditAction("review.import")
    }
}
