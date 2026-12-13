package gg.aquatic.bot.expiry

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.subuser.SubuserStatus
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.slf4j.LoggerFactory
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Tag("integration")
class LicenseExpirySweepIT {
    private val fixture = ExpiryFixture()
    private val clock = fixture.clock
    private val dms = fixture.dms
    private val holder = 1000L
    private val subuser = 2000L

    private fun run(sweep: LicenseExpirySweep = fixture.sweep()) = runBlocking { sweep.run() }

    @Test
    fun `one 7 day warning goes to the holder and the active subuser, also after a restart`() {
        val license = fixture.license(fixture.product(), holder, clock.instant().plus(Duration.ofDays(8)))
        fixture.subuser(license.id, subuser)
        fixture.subuser(license.id, 3000L, SubuserStatus.PENDING)
        val sweep = fixture.sweep()

        run(sweep)
        assertEquals(emptyList(), dms.attempts)

        clock.advance(Duration.ofHours(25))
        run(sweep)
        assertEquals(setOf(holder, subuser), dms.attempts.map { it.first }.toSet())
        assertEquals(2, dms.attempts.size)

        run(sweep)
        run(fixture.sweep())
        assertEquals(2, dms.attempts.size)
        assertEquals(mapOf("WARN_7D" to true), fixture.notices(license.id))
    }

    @Test
    fun `after downtime past both thresholds only the 1 day warning is sent`() {
        val license = fixture.license(fixture.product(), holder, clock.instant().plus(Duration.ofDays(8)))

        clock.advance(Duration.ofDays(7).plusHours(1))
        run()

        assertEquals(1, dms.to(holder).size)
        assertTrue("<t:" in dms.to(holder).single())
        assertEquals(mapOf("WARN_7D" to false, "WARN_1D" to true), fixture.notices(license.id))
        run(fixture.sweep())
        assertEquals(1, dms.attempts.size)
    }

    @Test
    fun `the roles end only after expiry plus the product grace, once`() {
        val product = fixture.product(grace = 2)
        val license = fixture.license(product, holder, clock.instant().plus(Duration.ofHours(1)))
        fixture.subuser(license.id, subuser)

        clock.advance(Duration.ofHours(2))
        run()
        assertEquals(mapOf(subuser to "ACTIVE"), fixture.grantStatuses(license.id))
        assertEquals(emptyList(), fixture.reconciled)

        clock.advance(Duration.ofMinutes(60))
        run()
        assertEquals(mapOf(subuser to "ENDED"), fixture.grantStatuses(license.id))
        assertEquals(setOf(holder, subuser), fixture.reconciled.toSet())
        assertEquals(listOf(license.id), fixture.inactive)
        assertEquals(1, dms.to(holder).count { "has expired" in it })
        assertEquals(1, dms.to(subuser).count { "expired" in it })

        run()
        run(fixture.sweep())
        assertEquals(listOf(license.id), fixture.inactive)
        assertEquals(2, fixture.reconciled.size)
        assertTrue(fixture.notices(license.id).containsKey("EXPIRED"))
    }

    @Test
    fun `a license without grace expires at its expiry`() {
        val license = fixture.license(fixture.product(), holder, clock.instant().plus(Duration.ofMinutes(10)))

        clock.advance(Duration.ofMinutes(10))
        run()

        assertEquals(listOf(holder), fixture.reconciled)
        assertEquals(listOf(license.id), fixture.inactive)
    }

    @Test
    fun `a listener that throws after a committed expiry leaves the expiry done and is not retried`() {
        val license = fixture.license(fixture.product(), holder, clock.instant().plus(Duration.ofMinutes(10)))
        var calls = 0
        val failing = LicenseInactiveListener { _, _, _ ->
            calls++
            error("listener down")
        }

        val logger = LoggerFactory.getLogger(LicenseExpirySweep::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        logger.addAppender(appender)

        try {
            clock.advance(Duration.ofMinutes(10))
            run(fixture.sweep(failing))

            assertEquals(1, calls)
            assertEquals(listOf(holder), fixture.reconciled)
            assertEquals(1, dms.to(holder).count { "has expired" in it })
            assertTrue(fixture.notices(license.id).containsKey("EXPIRED"))
            val errors = appender.list.filter { it.level == Level.ERROR }
            assertEquals(1, errors.count { "The inactive-license listener failed" in it.formattedMessage })
            assertTrue(errors.none { "The expiry of license" in it.formattedMessage })
            run(fixture.sweep(failing))
            assertEquals(1, calls)
        } finally {
            logger.detachAppender(appender)
        }
    }

    @Test
    fun `a license that never expires is never touched`() {
        fixture.license(fixture.product(), holder, null)

        clock.advance(Duration.ofDays(4000))
        run()

        assertEquals(emptyList(), dms.attempts)
        assertEquals(emptyList(), fixture.reconciled)
    }

    @Test
    fun `a renewal before the expiry keeps the access and arms new warnings`() {
        val license = fixture.license(fixture.product(), holder, clock.instant().plus(Duration.ofDays(2)))
        fixture.subuser(license.id, subuser)
        clock.advance(Duration.ofDays(1).plusHours(12))
        run()
        assertEquals(1, dms.to(holder).size)

        fixture.renew(license.id, clock.instant().plus(Duration.ofDays(30)))
        clock.advance(Duration.ofDays(1))
        run()

        assertEquals(mapOf(subuser to "ACTIVE"), fixture.grantStatuses(license.id))
        assertEquals(emptyList(), fixture.inactive)
        assertEquals(1, dms.to(holder).size)

        clock.advance(Duration.ofDays(22))
        run()
        assertEquals(2, dms.to(holder).size)
    }

    @Test
    fun `a closed holder DM does not stop the subuser DM or the run, and the claim stays`() {
        val license = fixture.license(fixture.product(), holder, clock.instant().plus(Duration.ofDays(3)))
        fixture.subuser(license.id, subuser)
        dms.results[holder] = DirectMessageResult.Closed

        run()

        assertEquals(1, dms.to(holder).size)
        assertEquals(1, dms.to(subuser).size)
        assertEquals(mapOf("WARN_7D" to true), fixture.notices(license.id))
        run()
        assertEquals(2, dms.attempts.size)
    }

    @Test
    fun `a staff-suspended license is not warned about`() {
        val license = fixture.license(fixture.product(), holder, clock.instant().plus(Duration.ofDays(3)))
        runBlocking {
            fixture.audited.write(Actor.Staff(1L), checkNotNull(Reason.parse("because tests"))) {
                fixture.licenses.setStaffSuspended(it, license.id, true)
            }
        }

        run()

        assertEquals(emptyList(), dms.attempts)
    }
}
