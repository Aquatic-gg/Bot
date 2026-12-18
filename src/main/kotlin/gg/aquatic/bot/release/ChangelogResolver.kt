package gg.aquatic.bot.release

import gg.aquatic.bot.product.Product
import java.time.Instant

/** Decides the text of a release at post time; [ReleaseChangelog] reads it from BuiltByBit. */
fun interface ChangelogResolver {
    suspend fun resolve(product: Product, claim: ReleaseClaim, now: Instant): ChangelogDecision
}
