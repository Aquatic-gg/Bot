package gg.aquatic.bot.release

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitUpdate
import gg.aquatic.bot.marketplace.builtbybit.BuiltByBitUpdateClient
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.stats.source.SourceRef
import gg.aquatic.bot.stats.source.SourceRefs
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant

/**
 * Decides the changelog of a release at post time. A product with a BuiltByBit listing gets the text of the update of
 * exactly that version; until the update exists, or while BuiltByBit cannot be read, the claim waits. After [HOLD] since
 * the claim the release is posted once without a changelog body rather than never; an update this code fails on is posted
 * that way at once, so no text of an update can keep a release from being announced. A product without a listing, or a bot
 * without a [client], keeps the text the claim stored.
 */
class ReleaseChangelog(private val client: BuiltByBitUpdateClient?) : ChangelogResolver {
    private val logger = LoggerFactory.getLogger(ReleaseChangelog::class.java)

    override suspend fun resolve(product: Product, claim: ReleaseClaim, now: Instant): ChangelogDecision {
        val source = client
        val listings = product.listings.filter { it.marketplace == Marketplace.BUILTBYBIT }
        val refs = listings.mapNotNull { listing -> (SourceRefs.parse(listing.url) as? SourceRef.BuiltByBit)?.let { listing to it.resourceId } }
        val (listing, resourceId) = refs.firstOrNull() ?: return stored(claim)
        if (source == null) return stored(claim)
        if (refs.map { it.second }.distinct().size > 1) {
            logger.debug("Product {} has BuiltByBit listings of different resources, the first one is used for release {}", product.slug, claim.tag)
        }
        val bare = ChangelogDecision.Post(claim.title, ReleaseText.NO_BBB_CHANGELOG, listing.url)
        val reason = try {
            when (val update = find(source, resourceId, claim.tag)) {
                is Found -> return ChangelogDecision.Post(
                    ReleaseText.title(product.name, update.update.title, claim.tag),
                    ReleaseText.bbbChangelog(update.update.message),
                    listing.url,
                )
                is Missing -> update.reason
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A read that fails comes back as a result, so this is a defect that the same text would hit on every retry.
            // Only the class is logged: the message of the failure can quote the update, which is text from outside.
            logger.warn("Release {} of {} is posted without a changelog, its BuiltByBit update could not be used: {}", claim.tag, product.slug, failure.javaClass.simpleName)
            return bare
        }
        if (now < claim.claimedAt.plus(HOLD)) return ChangelogDecision.Wait(reason)
        logger.warn("Release {} of {} is posted without a changelog, BuiltByBit gave none within {}: {}", claim.tag, product.slug, HOLD, reason)
        return bare
    }

    private fun stored(claim: ReleaseClaim) = ChangelogDecision.Post(claim.title, claim.body, claim.url)

    private suspend fun find(source: BuiltByBitUpdateClient, resourceId: Long, tag: String): Lookup {
        val versions = when (val result = source.versions(resourceId)) {
            is ProviderResult.Ok -> result.value
            else -> return Missing(describe(result))
        }
        val updates = when (val result = source.updates(resourceId)) {
            is ProviderResult.Ok -> result.value
            else -> return Missing(describe(result))
        }
        val update = ChangelogMatch.pick(tag, versions, updates) ?: return Missing("no BuiltByBit update for this version")
        return Found(update)
    }

    private fun describe(result: ProviderResult<List<*>>): String = when (result) {
        is ProviderResult.RateLimited -> "BuiltByBit rate limited, wait ${result.wait.seconds} s"
        is ProviderResult.Failed -> "BuiltByBit read failed: ${result.reason}"
        else -> "BuiltByBit read gave no answer"
    }

    private sealed interface Lookup

    private class Found(val update: BuiltByBitUpdate) : Lookup

    private class Missing(val reason: String) : Lookup

    companion object {
        val HOLD: Duration = Duration.ofHours(24)
    }
}
