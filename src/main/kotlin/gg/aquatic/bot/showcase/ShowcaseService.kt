package gg.aquatic.bot.showcase

import gg.aquatic.bot.app.Service
import gg.aquatic.bot.product.Product
import gg.aquatic.bot.product.ProductChangeListener
import gg.aquatic.bot.pings.PingButton
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.reconcile.RoleChangeLimiter
import gg.aquatic.bot.stats.StatsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps exactly one message per active product in the showcase channel, plus the release ping menu message while any active
 * product has a ping role. A pass sends the missing messages, edits the
 * ones whose card changed, deletes those of archived or unknown slots and sweeps the bot's own marked messages that no
 * slot refers to (a crash between sending and remembering leaves one). A message that was deleted is posted again.
 * The history is read once per pass; [refresh] trusts the stored message instead and lets an edit find out it is gone.
 *
 * Every Discord write waits for [limiter], so even a first pass over many products stays under Discord's rate limit.
 * One pass runs at a time. As a [ProductChangeListener] it only signals; the pass runs on its own worker.
 */
class ShowcaseService(
    private val products: suspend () -> List<Product>,
    private val stats: StatsStore,
    private val store: ShowcaseMessageStore,
    private val channel: ShowcaseChannel,
    private val renderer: ShowcaseRenderer,
    private val clock: Clock,
    private val limiter: RoleChangeLimiter = RoleChangeLimiter(WRITES_PER_WINDOW, WINDOW_MILLIS),
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Service, ProductChangeListener {
    override val name = "showcase"

    private val logger = LoggerFactory.getLogger(ShowcaseService::class.java)
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Mutex()
    private var worker: Job? = null

    override fun changed() {
        signals.trySend(Unit)
    }

    override suspend fun start() {
        worker = scope.launch {
            for (signal in signals) {
                try {
                    pass()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    logger.warn("Showcase pass after a registry change failed", failure)
                }
            }
        }
    }

    override suspend fun stop() {
        signals.close()
        scope.coroutineContext[Job]?.cancel()
        withTimeoutOrNull(STOP_GRACE) { worker?.join() }
    }

    /** Brings the whole channel in line with the registry. */
    suspend fun pass() = lock.withLock { if (usable()) fullPass() }

    /** Updates the one message of [productId] now, for example after a release; the rest of the channel is left alone. */
    suspend fun refresh(productId: Long) = lock.withLock { if (usable()) singlePass(productId) }

    private suspend fun usable(): Boolean {
        val problems = channel.problems()
        if (problems.isNotEmpty()) logger.warn("The showcase is skipped: {}", problems.joinToString("; "))
        return problems.isEmpty()
    }

    private suspend fun fullPass() {
        val cards = cards()
        val own = channel.ownMessages(MAX_HISTORY)
        val rows = store.all()
        val removed = mutableSetOf<Long>()

        for (row in rows.filter { it.slot !in cards }) {
            if (row.channelId == channel.channelId) {
                delete(row.messageId)
                removed += row.messageId
            }
            store.remove(row.slot)
        }

        val bySlot = rows.associateBy { it.slot }
        val shown = mutableSetOf<Long>()
        for ((slot, card) in cards) {
            val row = bySlot[slot]
            val seen = when {
                row == null || row.messageId in own.ids -> Seen.PRESENT
                own.truncated -> Seen.UNKNOWN
                else -> Seen.GONE
            }
            shown += publish(slot, card, row, seen)
        }

        for (message in own.messages) {
            if (message.marked && message.id !in shown && message.id !in removed) {
                logger.info("Deleting an unreferenced showcase message")
                delete(message.id)
            }
        }
    }

    private suspend fun singlePass(productId: Long) {
        val product = products().firstOrNull { it.id == productId && it.status == ProductStatus.ACTIVE } ?: return
        val slot = ShowcaseSlot.product(productId)
        publish(slot, renderer.render(product, stats.find(productId)), store.find(slot), Seen.PRESENT)
    }

    private suspend fun cards(): Map<String, ShowcaseCard> {
        val numbers = stats.all()
        val active = products().filter { it.status == ProductStatus.ACTIVE }
        val cards = active.associate { ShowcaseSlot.product(it.id) to renderer.render(it, numbers[it.id]) }
        return if (active.any { it.pingRoleId != null }) cards + (ShowcaseSlot.PING_MENU to renderer.pingMenu(PingButton.OPEN_ID)) else cards
    }

    /** Makes [slot] show [card] and returns the id of its message. */
    private suspend fun publish(slot: String, card: ShowcaseCard, row: ShowcaseMessage?, seen: Seen): Long {
        val current = row?.takeIf { it.channelId == channel.channelId && seen != Seen.GONE } ?: return create(slot, card)
        if (current.contentHash == card.hash && seen == Seen.PRESENT) return current.messageId
        limiter.acquire()
        return when (channel.edit(current.messageId, card)) {
            EditResult.Edited -> {
                store.save(current.copy(contentHash = card.hash, updatedAt = clock.instant()))
                current.messageId
            }
            EditResult.Missing -> create(slot, card)
        }
    }

    private suspend fun create(slot: String, card: ShowcaseCard): Long {
        limiter.acquire()
        val id = channel.send(card)
        store.save(ShowcaseMessage(slot, channel.channelId, id, card.hash, clock.instant()))
        return id
    }

    private suspend fun delete(messageId: Long) {
        limiter.acquire()
        channel.delete(messageId)
    }

    /** What the history says about a stored message: there, gone, or not known because the history was cut short. */
    private enum class Seen { PRESENT, GONE, UNKNOWN }

    companion object {
        const val WRITES_PER_WINDOW = 4
        const val WINDOW_MILLIS = 5_000L
        const val MAX_HISTORY = 500
        val STOP_GRACE = 1.seconds
    }
}
