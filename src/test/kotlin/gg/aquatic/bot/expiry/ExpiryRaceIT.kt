package gg.aquatic.bot.expiry

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Tag("integration")
class ExpiryRaceIT {
    private val fixture = ExpiryFixture()

    @Test
    fun `a renewal holding the license row wins over an expiry that is already due`() = runBlocking {
        val license = fixture.license(fixture.product(), 1000L, fixture.clock.instant().plus(Duration.ofHours(1)))
        fixture.subuser(license.id, 2000L)
        fixture.clock.advance(Duration.ofHours(2))
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val renewal = async(Dispatchers.IO) {
            fixture.audited.write(Actor.Staff(1L), checkNotNull(Reason.parse("because tests"))) {
                fixture.licenses.setExpiry(it, license.id, fixture.clock.instant().plus(Duration.ofDays(30)))
                locked.countDown()
                assertTrue(release.await(10, TimeUnit.SECONDS))
            }
        }
        assertTrue(locked.await(10, TimeUnit.SECONDS))

        val sweep = async(Dispatchers.IO) { fixture.sweep().run() }
        fixture.awaitLockWait()
        release.countDown()
        renewal.await()
        sweep.await()

        assertEquals(mapOf(2000L to "ACTIVE"), fixture.grantStatuses(license.id))
        assertEquals(emptyList(), fixture.inactive)
        assertEquals(emptyList(), fixture.reconciled)
    }

    @Test
    fun `two sweeps over one due license expire it once`() = runBlocking {
        val license = fixture.license(fixture.product(), 1000L, fixture.clock.instant().plus(Duration.ofHours(1)))
        fixture.subuser(license.id, 2000L)
        fixture.clock.advance(Duration.ofHours(2))

        listOf(async(Dispatchers.IO) { fixture.sweep().run() }, async(Dispatchers.IO) { fixture.sweep().run() }).forEach { it.await() }

        assertEquals(listOf(license.id), fixture.inactive)
        assertEquals(mapOf(2000L to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(1, fixture.dms.to(1000L).size)
    }
}
