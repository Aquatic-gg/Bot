package gg.aquatic.bot.release

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class FakeReleaseChannel : ReleaseChannel {
    val posts = CopyOnWriteArrayList<ReleaseAnnouncement>()
    private val failures = AtomicInteger()
    private val ids = AtomicInteger(1000)

    @Volatile
    var problems: List<String> = emptyList()

    /** The next [times] posts throw, as Discord does when it is down. */
    fun failNext(times: Int) = failures.set(times)

    @Volatile
    var available = true

    override suspend fun available(): Boolean = available

    override suspend fun problems(): List<String> = problems

    override suspend fun post(announcement: ReleaseAnnouncement): Long {
        if (failures.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) throw IllegalStateException("Discord is down")
        posts += announcement
        return ids.incrementAndGet().toLong()
    }
}
