package gg.aquatic.bot.verify.review

import gg.aquatic.bot.audit.Actor
import gg.aquatic.bot.audit.AuditBurstLimit
import gg.aquatic.bot.audit.AuditLog
import gg.aquatic.bot.audit.AuditTable
import gg.aquatic.bot.audit.Reason
import gg.aquatic.bot.audit.Subjects
import gg.aquatic.bot.config.VerifyConfig
import gg.aquatic.bot.discord.DirectMessageResult
import gg.aquatic.bot.expiry.ExpiryFixture
import gg.aquatic.bot.license.LicenseCascade
import gg.aquatic.bot.license.LicenseInactiveListener
import gg.aquatic.bot.license.LicenseService
import gg.aquatic.bot.license.LicenseSource
import gg.aquatic.bot.license.LicenseSync
import gg.aquatic.bot.license.ReconcileTrigger
import gg.aquatic.bot.lookup.UserLookup
import gg.aquatic.bot.marketplace.MarketplacePurchase
import gg.aquatic.bot.marketplace.PurchaseState
import gg.aquatic.bot.marketplace.link.LinkResult
import gg.aquatic.bot.marketplace.link.PurchaseLinker
import gg.aquatic.bot.marketplace.store.PurchaseLinks
import gg.aquatic.bot.privacy.ErasureResult
import gg.aquatic.bot.privacy.ErasureService
import gg.aquatic.bot.product.Marketplace
import gg.aquatic.bot.punishment.ChargebackHook
import gg.aquatic.bot.punishment.PaymentRef
import gg.aquatic.bot.punishment.PunishmentCascade
import gg.aquatic.bot.punishment.PunishmentStore
import gg.aquatic.bot.punishment.VerificationGuard
import gg.aquatic.bot.testkit.OperationBarrier
import gg.aquatic.bot.testkit.RecordingAuditTrail
import gg.aquatic.bot.verify.ClaimFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Tag
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Tag("integration")
class ReviewServiceIT {
    private class RecordingChannel : ReviewChannel {
        val posted = mutableListOf<ReviewCard>()
        val flags = CopyOnWriteArrayList<ClaimFlag>()
        val decided = CopyOnWriteArrayList<Pair<Long, String>>()
        val reminders = CopyOnWriteArrayList<Long>()
        var beforeEdit: suspend (Long) -> Unit = {}
        var afterReminder: suspend (Long) -> Unit = {}
        var refuseReminder = false
        var uncertainReminder = false
        var failEdit = false
        var failPost = false
        var unfit = false
        var checkBarrier: OperationBarrier? = null
        private var nextId = 9000L

        override suspend fun problems(): List<String> {
            checkBarrier?.pause()
            return if (unfit) listOf("@everyone can view the review channel") else emptyList()
        }

        override suspend fun postReview(card: ReviewCard): Long {
            if (failPost) throw ReviewChannelUnavailable("down")
            return synchronized(posted) {
                posted += card
                nextId++
            }
        }

        override suspend fun postFlag(flag: ClaimFlag) {
            flags += flag
        }

        override suspend fun postReminder(reviewId: Long) {
            if (refuseReminder) throw ReviewChannelUnavailable("offline")
            reminders += reviewId
            afterReminder(reviewId)
            check(!uncertainReminder) { "connection lost" }
        }

        override suspend fun markDecided(messageId: Long, text: String) {
            beforeEdit(messageId)
            check(!failEdit)
            decided += messageId to text
        }
    }

    private val fixture = ExpiryFixture()
    private val erasure = ErasureService(fixture.database, fixture.clock)
    private val channel = RecordingChannel()
    private val punishments = PunishmentStore(
        fixture.database,
        fixture.audited,
        PunishmentCascade(ReconcileTrigger { fixture.reconciled += it }, fixture.dms, LicenseInactiveListener { id, _, _ -> fixture.inactive += id }),
        fixture.grants,
        fixture.licenses,
        fixture.policies,
        fixture.clock,
    )
    private val links = PurchaseLinks(fixture.database)
    private val reviews = ReviewStore(fixture.database)
    private val cascade = LicenseCascade(
        fixture.grants,
        fixture.policies,
        fixture.dms,
        ReconcileTrigger { fixture.reconciled += it },
        LicenseInactiveListener { id, _, _ -> fixture.inactive += id },
        fixture.clock,
    )
    private val licenseService = LicenseService(fixture.audited, fixture.licenses, fixture.policies, cascade, fixture.clock)
    private val flags = ClaimFlags(
        fixture.audited,
        channel,
        fixture.clock,
        erasure.operations,
        AuditBurstLimit(fixture.clock, 100, "claim conflicts", LoggerFactory.getLogger(ReviewServiceIT::class.java)),
    )
    private val product = fixture.product()
    private val names = mutableMapOf(product to "Crates")
    private val service = ReviewService(
        fixture.audited, reviews, links, licenseService, fixture.licenses, punishments, channel, flags, fixture.dms,
        { names[it] }, fixture.clock, erasure.operations,
    )
    private val linker = PurchaseLinker(
        fixture.audited, VerificationGuard(punishments), fixture.licenses, LicenseSync(fixture.licenses, cascade), links, fixture.clock,
        ReviewOtherClaims(reviews),
    )
    private val proof = Proof("proof.png", "image/png", 1000, "https://cdn.discordapp.com/attachments/1/2/proof.png")
    private val reason = checkNotNull(Reason.parse("proof checked"))
    private val staff = 111L
    private val payment = PaymentRef(Marketplace.BUILTBYBIT, "42-7")

    private fun submit(user: Long, product: Long = this.product, ref: String? = "42-7") =
        runBlocking { service.submit(user, Marketplace.BUILTBYBIT, product, ref?.let { PaymentRef(Marketplace.BUILTBYBIT, it) }, "my note", proof) }

    private fun approve(reviewId: Long, by: Long = staff, duration: Duration? = null, isStaff: Boolean = true) =
        runBlocking { service.decide(by, isStaff, reviewId, true, reason, duration) }

    private fun deny(reviewId: Long, by: Long = staff) = runBlocking { service.decide(by, true, reviewId, false, reason, null) }

    private fun submitted(user: Long, ref: String? = "42-7") = assertIs<SubmitResult.Submitted>(submit(user, ref = ref)).reviewId

    private fun status(reviewId: Long) = checkNotNull(runBlocking { reviews.find(reviewId) }).status

    private fun auditRows(action: String): Int = runBlocking {
        fixture.database.transaction { AuditTable.selectAll().where { AuditTable.action eq action }.count().toInt() }
    }

    private fun licensesOf(user: Long) = runBlocking { fixture.licenses.licensesOf(user) }

    private suspend fun erase(user: Long) = erasure.confirm(erasure.request(user), staff, reviewed = true)

    @Test
    fun `manual review admission cannot race a member erasure`() = runBlocking {
        val check = OperationBarrier()
        channel.checkBarrier = check
        val pending = async { service.submit(12L, Marketplace.BUILTBYBIT, product, payment, null, proof) }
        check.awaitEntry()
        assertEquals(ErasureResult.BLOCKED, erase(12L))
        channel.unfit = true
        check.release()
        assertEquals(SubmitResult.StaffUnreachable, pending.await())
        assertEquals(ErasureResult.ERASED, erase(12L))
    }

    @Test
    fun `a flag protects both parties through the final Discord permission check`() = runBlocking {
        val check = OperationBarrier()
        channel.checkBarrier = check
        val sender = ClaimFlags(fixture.audited, CheckedReviewChannel(channel), fixture.clock, erasure.operations)
        val claimant = fixture.database.transaction { Subjects.idOf(this, 13L) }
        val pending = async { sender.conflict(payment, 13L, 12L, product, claimant) }
        check.awaitEntry()
        assertEquals(ErasureResult.BLOCKED, erase(12L))
        assertEquals(ErasureResult.BLOCKED, erase(13L))
        check.release()
        pending.await()
        assertEquals(listOf(ClaimFlag(Marketplace.BUILTBYBIT, "42-7", 13L, 12L)), channel.flags)
        assertEquals(ErasureResult.ERASED, erase(12L))
        assertEquals(ErasureResult.ERASED, erase(13L))
    }

    @Test
    fun `a cancelled claim flag releases both members without posting`() = runBlocking {
        val check = OperationBarrier()
        channel.checkBarrier = check
        val sender = ClaimFlags(fixture.audited, CheckedReviewChannel(channel), fixture.clock, erasure.operations)
        val claimant = fixture.database.transaction { Subjects.idOf(this, 13L) }
        val pending = async { sender.conflict(payment, 13L, 12L, product, claimant) }
        check.awaitEntry()
        pending.cancelAndJoin()
        assertEquals(ErasureResult.ERASED, erase(12L))
        assertEquals(ErasureResult.ERASED, erase(13L))
        assertTrue(channel.flags.isEmpty())
    }

    @Test
    fun `the audit limit still checks erasure before reporting a delayed conflict`() = runBlocking {
        val privacy = ErasureService(fixture.database, fixture.clock)
        val limited = ClaimFlags(
            fixture.audited, channel, fixture.clock, privacy.operations,
            AuditBurstLimit(fixture.clock, 1, "claim conflicts", LoggerFactory.getLogger(ReviewServiceIT::class.java)),
        )
        assertIs<DecideResult.Approved>(approve(submitted(12L), duration = Duration.ofHours(1)))
        fixture.clock.advance(Duration.ofHours(2))
        suspend fun claimant(id: Long) = fixture.database.transaction { Subjects.idOf(this, id) }
        limited.conflict(payment, 13L, 12L, product, claimant(13L))
        limited.conflict(payment, 14L, 12L, product, claimant(14L))
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(12L), staff, reviewed = true))
        limited.conflict(payment, 15L, 12L, product, claimant(15L))
        assertEquals(
            listOf(ClaimFlag(Marketplace.BUILTBYBIT, "42-7", 13L, 12L), ClaimFlag(Marketplace.BUILTBYBIT, "42-7", 14L, 12L)),
            channel.flags,
        )
        assertEquals(1, auditRows("verify.claim_conflict"))
    }

    @Test
    fun `a claim conflict cannot restore its erased claimant or report a new identity at the audit limit`() = runBlocking {
        val privacy = ErasureService(fixture.database, fixture.clock)
        val limited = ClaimFlags(
            fixture.audited, channel, fixture.clock, privacy.operations,
            AuditBurstLimit(fixture.clock, 1, "claim conflicts", LoggerFactory.getLogger(ReviewServiceIT::class.java)),
        )
        val purchase = MarketplacePurchase(payment, "7", product, null, PurchaseState.Active(null))
        assertIs<LinkResult.Linked>(linker.link(12L, purchase))
        val decisions = mutableListOf<Long>()
        for (claimant in listOf(13L, 14L)) {
            val result = linker.link(claimant, purchase) { original ->
                decisions += original
                assertEquals(original, fixture.database.transaction { Subjects.existing(this, claimant) })
                assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(claimant), staff, reviewed = true))
                val current = if (claimant == 14L) fixture.database.transaction { Subjects.idOf(this, claimant) } else null
                limited.conflict(payment, claimant, 12L, product, original)
                assertEquals(current, fixture.database.transaction { Subjects.existing(this, claimant) })
            }
            assertEquals(LinkResult.AlreadyClaimed, result)
        }
        assertEquals(2, decisions.distinct().size)
        assertEquals(emptyList(), channel.flags)
        assertEquals(0, auditRows("verify.claim_conflict"))
    }

    @Test
    fun `the signed staff lookup cannot resolve an erased holder through an old license id`() = runBlocking {
        val privacy = ErasureService(fixture.database, fixture.clock)
        val lookup = UserLookup(
            fixture.database, fixture.licenses, fixture.grants, punishments, fixture.policies, RecordingAuditTrail(), fixture.clock,
        )
        val license = fixture.license(product, 12L, fixture.clock.instant())
        val actor = Actor.Staff(staff)
        assertEquals(12L, lookup.license(actor, emptySet(), license.id, "/licenses/{id}")?.holderId)
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(12L), staff, reviewed = true))
        assertEquals(null, lookup.license(actor, emptySet(), license.id, "/licenses/{id}"))
        assertEquals(emptyList(), lookup.profile(actor, emptySet(), 12L, "/users/{id}").licenses)
    }

    @Test
    fun `immutable review and conflict snapshots contain no payment reference`() = runBlocking {
        val audit = AuditLog(fixture.database)
        assertIs<DecideResult.Approved>(approve(submitted(12L)))
        assertEquals(SubmitResult.ClaimedByOther, submit(14L))
        val rows = audit.historyOfUser(12L) + audit.historyOfUser(14L)
        assertEquals(1, auditRows("verify.claim_conflict"))
        assertEquals(emptyList(), rows.filter { it.after?.toJson()?.contains("42-7") == true })
    }

    @Test
    fun `erasure leaves the chargeback block on both user and payment in effect`() = runBlocking {
        val privacy = ErasureService(fixture.database, fixture.clock)
        ChargebackHook(punishments).chargeback(payment, 9L)
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(9L), staff, reviewed = true))
        assertEquals(SubmitResult.Blacklisted, submit(2L))
        assertEquals(SubmitResult.Blacklisted, submit(9L, ref = null))
    }

    @Test
    fun `a pending case blocks erasure but a denied proof is deleted`() = runBlocking {
        val privacy = ErasureService(fixture.database, fixture.clock)
        val id = submitted(12L)
        val request = privacy.request(12L)
        assertEquals(ErasureResult.BLOCKED, privacy.confirm(request, staff, reviewed = true))
        assertEquals(ReviewStatus.PENDING, status(id))
        assertEquals(DecideResult.Denied, deny(id))
        assertEquals(ErasureResult.ERASED, privacy.confirm(request, staff, reviewed = true))
        assertEquals(null, reviews.find(id))
    }

    @Test
    fun `an erased manual approval can neither grant a marketplace license nor pay for another review`() = runBlocking {
        val privacy = ErasureService(fixture.database, fixture.clock)
        val id = submitted(12L)
        val other = submitted(13L)
        assertIs<DecideResult.Approved>(approve(id, duration = Duration.ofHours(1)))
        fixture.clock.advance(Duration.ofHours(2))
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(12L), staff, reviewed = true))
        assertEquals(null, reviews.find(id))
        assertEquals(DecideResult.ClaimedByOther, approve(other))
        assertEquals(SubmitResult.ClaimedByOther, submit(14L))
        val purchase = MarketplacePurchase(payment, "7", product, null, PurchaseState.Active(null))
        assertEquals(LinkResult.AlreadyClaimed, linker.link(14L, purchase))
        assertEquals(emptyList(), licensesOf(14L))
        assertEquals(0, channel.flags.size)
    }

    @Test
    fun `deleting the purchaser drops buyer information without releasing the payment`() = runBlocking {
        val privacy = ErasureService(fixture.database, fixture.clock)
        val end = fixture.clock.instant().plusSeconds(60)
        val purchase = MarketplacePurchase(payment, "7", product, end, PurchaseState.Active(end))
        assertIs<LinkResult.Linked>(linker.link(12L, purchase))
        fixture.clock.advance(Duration.ofMinutes(2))
        assertEquals(ErasureResult.ERASED, privacy.confirm(privacy.request(12L), staff, reviewed = true))
        assertEquals(null, links.find(payment))
        assertEquals(SubmitResult.ClaimedByOther, submit(14L))
        val renewed = MarketplacePurchase(payment, "7", product, null, PurchaseState.Active(null))
        assertEquals(LinkResult.AlreadyClaimed, linker.link(12L, renewed))
        assertEquals(emptyList(), licensesOf(12L))
    }

    private fun maintenance() = ReviewMaintenanceJob(
        VerifyConfig(42, reminderDays = 2, expiryDays = 7), fixture.audited, reviews, CheckedReviewChannel(channel),
        fixture.dms, fixture.clock,
    )

    private fun pending(user: Long = 1L, withoutMessage: Boolean = false): Long {
        val id = submitted(user, ref = null)
        runBlocking {
            fixture.database.transaction {
                VerificationReviewTable.update({ VerificationReviewTable.id eq id }) {
                    it[createdAt] = fixture.clock.instant().atOffset(ZoneOffset.UTC)
                    if (withoutMessage) it[messageId] = null
                }
            }
        }
        return id
    }

    @Test
    fun `only one reminder survives concurrent jobs and a restart at the configured ages`() {
        val id = pending()
        fixture.clock.advance(Duration.ofDays(2).minusSeconds(1))
        runBlocking { maintenance().run() }
        assertTrue(channel.reminders.isEmpty())
        fixture.clock.advance(Duration.ofSeconds(1))
        runBlocking {
            (1..4).map { async(Dispatchers.IO) { maintenance().run() } }.awaitAll()
            maintenance().run()
        }
        assertEquals(listOf(id), channel.reminders)
        assertEquals(1, auditRows("verify.review_reminder_attempt"))
        fixture.clock.advance(Duration.ofDays(5).minusSeconds(1))
        runBlocking { maintenance().run() }
        assertEquals(ReviewStatus.PENDING, status(id))
        fixture.clock.advance(Duration.ofSeconds(1))
        runBlocking { repeat(2) { maintenance().run() } }
        assertEquals(ReviewStatus.EXPIRED, status(id))
        assertEquals(1, auditRows("verify.review_expire"))
        assertEquals(9000L, channel.decided.single().first)
        assertTrue(fixture.dms.to(1L).single().contains("/verify manual"))
        assertEquals(DecideResult.AlreadyDecided, approve(id))
        assertIs<SubmitResult.Submitted>(submit(1L))
    }

    @Test
    fun `a definitely unposted reminder waits for recovery but an uncertain send is not repeated`() {
        val id = pending()
        fixture.clock.advance(Duration.ofDays(2))
        channel.unfit = true
        runBlocking { maintenance().run() }
        channel.unfit = false
        channel.refuseReminder = true
        runBlocking { maintenance().run() }
        assertTrue(channel.reminders.isEmpty())
        channel.refuseReminder = false
        channel.uncertainReminder = true
        runBlocking { maintenance().run() }
        channel.uncertainReminder = false
        runBlocking { maintenance().run() }
        assertEquals(listOf(id), channel.reminders)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `a stalled card edit cannot block the private notice or the next expiry`() = runTest {
        pending()
        pending(2L)
        channel.beforeEdit = { if (it == 9000L) awaitCancellation() }
        fixture.clock.advance(Duration.ofDays(7))

        maintenance().run()

        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals(9001L, channel.decided.single().first)
        for (user in 1L..2L) assertTrue(fixture.dms.to(user).single().contains("/verify manual"))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `a timed out reminder stays claimed while later requests still reach staff`() = runTest {
        val first = pending()
        val second = pending(2L)
        channel.afterReminder = { if (it == first) awaitCancellation() }
        fixture.clock.advance(Duration.ofDays(2))

        maintenance().run()
        maintenance().run()

        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals(listOf(first, second), channel.reminders)
    }

    @Test
    fun `cancelling maintenance during a card edit stops delivery`() = runTest {
        pending()
        channel.beforeEdit = { throw CancellationException("stopping") }
        fixture.clock.advance(Duration.ofDays(7))

        assertFailsWith<CancellationException> { maintenance().run() }

        assertTrue(fixture.dms.attempts.isEmpty())
    }

    @Test
    fun `expiry skips reminders even with no card and a failed edit cannot prevent the private notice`() {
        val missing = pending(withoutMessage = true)
        val closed = pending(2L)
        val other = pending(3L)
        fixture.dms.results[2L] = DirectMessageResult.Closed
        channel.failEdit = true
        channel.unfit = true
        fixture.clock.advance(Duration.ofDays(7))
        runBlocking { maintenance().run() }
        assertTrue(channel.reminders.isEmpty())
        for (id in listOf(missing, closed, other)) assertEquals(ReviewStatus.EXPIRED, status(id))
        for (user in 1L..3L) assertTrue(fixture.dms.to(user).single().contains("/verify manual"))
    }

    @Test
    fun `expiry racing approval leaves one decision and never expires a granted license`() {
        val id = pending()
        fixture.clock.advance(Duration.ofDays(7))
        val result = runBlocking {
            val decision = async(Dispatchers.IO) { service.decide(staff, true, id, true, reason, null) }
            val expiry = async(Dispatchers.IO) { maintenance().run() }
            expiry.await()
            decision.await()
        }
        if (result is DecideResult.Approved) {
            assertEquals(ReviewStatus.APPROVED, status(id))
            assertEquals(1, licensesOf(1L).size)
        } else {
            assertEquals(DecideResult.AlreadyDecided, result)
            assertEquals(ReviewStatus.EXPIRED, status(id))
            assertTrue(licensesOf(1L).isEmpty())
        }
        assertEquals(1, auditRows("verify.review_expire") + auditRows("verify.review_approve"))
        assertEquals(1, channel.decided.size)
        assertEquals(1, fixture.dms.to(1L).size)
    }

    @Test
    fun `a submission is stored pending, posted to staff with its message id and audited`() {
        val id = submitted(1L)

        assertEquals(ReviewStatus.PENDING, status(id))
        assertEquals(listOf(id), channel.posted.map { it.reviewId })
        assertEquals(9000L, runBlocking { reviews.find(id) }?.messageId)
        assertEquals(1, auditRows("verify.review_submit"))
        assertEquals(emptyList(), licensesOf(1L))
    }

    @Test
    fun `an approval gives a license of the marketplace with the chosen expiry, closes the card and tells the member`() {
        val id = submitted(1L)

        val result = assertIs<DecideResult.Approved>(approve(id, duration = Duration.ofDays(30)))

        val license = licensesOf(1L).single()
        assertEquals(result.licenseId, license.id)
        assertEquals(LicenseSource.BUILTBYBIT, license.source)
        assertEquals(fixture.clock.instant().plus(Duration.ofDays(30)), license.expiresAt)
        assertEquals(ReviewStatus.APPROVED, status(id))
        assertEquals(1, auditRows("verify.review_approve"))
        assertEquals(1, channel.decided.size)
        assertEquals(1, fixture.dms.to(1L).size)
    }

    @Test
    fun `a denial gives nothing and the member is told the reason`() {
        val id = submitted(1L)

        assertEquals(DecideResult.Denied, deny(id))

        assertEquals(emptyList(), licensesOf(1L))
        assertEquals(ReviewStatus.DENIED, status(id))
        assertTrue(fixture.dms.to(1L).single().contains("proof checked"))
        assertEquals(1, auditRows("verify.review_deny"))
    }

    @Test
    fun `a click by someone without the staff permission or on one's own review writes nothing`() {
        val id = submitted(1L)

        assertEquals(DecideResult.NotStaff, approve(id, by = 5L, isStaff = false))
        assertEquals(DecideResult.SelfDecision, approve(id, by = 1L))

        assertEquals(ReviewStatus.PENDING, status(id))
        assertEquals(emptyList(), licensesOf(1L))
        assertEquals(0, auditRows("verify.review_approve"))
    }

    @Test
    fun `a decided review cannot be decided again`() {
        val id = submitted(1L)
        approve(id)

        assertEquals(DecideResult.AlreadyDecided, deny(id))
        assertEquals(DecideResult.AlreadyDecided, approve(id, by = 112L))
        assertEquals(1, licensesOf(1L).size)
    }

    @Test
    fun `a second pending review of the same product is refused and a fourth pending review is too many`() {
        submitted(1L)
        assertEquals(SubmitResult.AlreadyPending, submit(1L, ref = null))

        val others = (1..3).map { fixture.product("p$it").also { id -> names[id] = "P$it" } }
        assertIs<SubmitResult.Submitted>(submit(1L, others[0], null))
        assertIs<SubmitResult.Submitted>(submit(1L, others[1], null))
        assertEquals(SubmitResult.TooManyPending, submit(1L, others[2], null))
        assertEquals(3, channel.posted.size)
    }

    @Test
    fun `concurrent submissions of one member never leave more than three pending`() {
        val many = (1..8).map { fixture.product("q$it").also { id -> names[id] = "Q$it" } }

        val results = runBlocking {
            many.map { id -> async(Dispatchers.IO) { service.submit(1L, Marketplace.BUILTBYBIT, id, null, null, proof) } }.awaitAll()
        }

        val submitted = results.filterIsInstance<SubmitResult.Submitted>().map { it.reviewId }
        assertEquals(3, submitted.distinct().size)
        assertEquals(submitted.sorted(), channel.posted.map { it.reviewId }.sorted())
        val messages = runBlocking { submitted.map { reviews.find(it)?.messageId } }
        assertEquals(setOf(9000L, 9001L, 9002L), messages.toSet())
        assertEquals(5, results.count { it == SubmitResult.TooManyPending })
    }

    @Test
    fun `a review channel that became unfit takes no submission and stores nothing, and the same member can submit once it is fixed`() {
        channel.unfit = true

        assertEquals(SubmitResult.StaffUnreachable, submit(1L))

        assertEquals(0, auditRows("verify.review_submit"))
        assertEquals(0, channel.posted.size)
        channel.unfit = false
        assertIs<SubmitResult.Submitted>(submit(1L))
    }

    @Test
    fun `a card that cannot be posted discards the review and the member may submit again`() {
        channel.failPost = true

        assertEquals(SubmitResult.StaffUnreachable, submit(1L))

        channel.failPost = false
        val again = assertIs<SubmitResult.Submitted>(submit(1L))
        assertEquals(ReviewStatus.PENDING, status(again.reviewId))
        assertEquals(1, auditRows("verify.review_discard"))
    }

    @Test
    fun `two staff members approving at once give exactly one license`() {
        val id = submitted(1L)

        val results = runBlocking {
            listOf(111L, 112L).map { staffId -> async(Dispatchers.IO) { service.decide(staffId, true, id, true, reason, null) } }.awaitAll()
        }

        assertEquals(1, results.count { it is DecideResult.Approved })
        assertEquals(1, results.count { it == DecideResult.AlreadyDecided })
        assertEquals(1, licensesOf(1L).size)
    }

    @Test
    fun `a payment approved by staff for one member is refused to another member claiming it through the marketplace`() {
        approve(submitted(1L))

        val purchase = MarketplacePurchase(payment, "7", product, null, PurchaseState.Active(null))

        assertEquals(LinkResult.AlreadyClaimed, runBlocking { linker.link(2L, purchase) })
        assertEquals(emptyList(), licensesOf(2L))
    }

    @Test
    fun `a payment already linked to a member cannot be approved for a second member, even by a review that was pending before`() {
        val pending = submitted(2L)
        val purchase = MarketplacePurchase(payment, "7", product, null, PurchaseState.Active(null))
        assertIs<LinkResult.Linked>(runBlocking { linker.link(1L, purchase) })

        assertEquals(DecideResult.ClaimedByOther, approve(pending))

        assertEquals(emptyList(), licensesOf(2L))
        assertEquals(ReviewStatus.PENDING, status(pending))
    }

    @Test
    fun `naming a payment another member holds is refused, flagged to staff once and audited once however often it is repeated`() {
        val purchase = MarketplacePurchase(payment, "7", product, null, PurchaseState.Active(null))
        assertIs<LinkResult.Linked>(runBlocking { linker.link(1L, purchase) })

        assertEquals(SubmitResult.ClaimedByOther, submit(2L))
        assertEquals(SubmitResult.ClaimedByOther, submit(2L))

        assertEquals(1, channel.flags.size)
        assertEquals(1, auditRows("verify.claim_conflict"))
        assertEquals(0, channel.posted.size)
        assertEquals(SubmitResult.AlreadyYours, submit(1L))
    }

    @Test
    fun `an approval never writes a purchase row, because the poller would take that license back`() {
        assertIs<DecideResult.Approved>(approve(submitted(1L)))

        assertEquals(null, runBlocking { links.find(payment) })
    }

    @Test
    fun `a blacklisted payment or member cannot submit, and a review pending before the blacklisting cannot be approved`() {
        val pending = submitted(1L)
        runBlocking { ChargebackHook(punishments).chargeback(payment, 9L) }

        assertEquals(SubmitResult.Blacklisted, submit(2L))
        assertEquals(SubmitResult.Blacklisted, submit(9L, ref = null))
        assertEquals(DecideResult.Blacklisted, approve(pending))
        assertEquals(emptyList(), licensesOf(1L))
        assertEquals(ReviewStatus.PENDING, status(pending))
    }
}
