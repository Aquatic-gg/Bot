package gg.aquatic.bot.stats

import gg.aquatic.bot.stats.source.MarketSnapshot
import gg.aquatic.bot.stats.source.SourceRef
import java.time.Instant

/**
 * The last good marketplace numbers of a product and when the source was last asked. [sourceRef] says which source the
 * numbers belong to; a failure leaves them in place, a different source discards them.
 */
data class MarketStats(
    val sourceRef: String? = null,
    val version: String? = null,
    val mcVersions: List<String> = emptyList(),
    val rating: Double? = null,
    val reviews: Int? = null,
    val versionChangedAt: Instant? = null,
    val fetchedAt: Instant? = null,
    val failedAt: Instant? = null,
    val error: String? = null,
) {
    /** The last attempt either way, or null when the source was never asked. */
    val lastAttemptAt: Instant? get() = listOfNotNull(fetchedAt, failedAt).maxOrNull()

    val lastAttemptFailed: Boolean get() = failedAt != null && (fetchedAt == null || failedAt >= fetchedAt)

    /**
     * An answer from [ref] at [at]. A part the answer left out keeps its last good value; a version that differs from
     * the stored one is stamped as changed now, while a first version has no change time (it may be old).
     */
    fun succeeded(ref: SourceRef, snapshot: MarketSnapshot, at: Instant): MarketStats {
        val base = ownedBy(ref)
        val changed = snapshot.version != null && base.version != null && snapshot.version != base.version
        return base.copy(
            version = snapshot.version ?: base.version,
            mcVersions = snapshot.mcVersions.ifEmpty { base.mcVersions },
            rating = snapshot.rating ?: base.rating,
            reviews = snapshot.reviews ?: base.reviews,
            versionChangedAt = if (changed) at else base.versionChangedAt,
            fetchedAt = at,
            failedAt = null,
            error = null,
        )
    }

    /** A failed ask of [ref] at [at]: the numbers of the same source stay, those of another source are dropped. */
    fun failed(ref: SourceRef, reason: String, at: Instant): MarketStats =
        ownedBy(ref).copy(failedAt = at, error = reason.take(MAX_ERROR))

    private fun ownedBy(ref: SourceRef): MarketStats = if (sourceRef == ref.key) this else MarketStats(sourceRef = ref.key)

    companion object {
        const val MAX_ERROR = 64
    }
}
