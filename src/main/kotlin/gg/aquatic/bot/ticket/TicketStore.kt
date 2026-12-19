package gg.aquatic.bot.ticket

import gg.aquatic.bot.audit.AuditAction
import gg.aquatic.bot.audit.AuditScope
import gg.aquatic.bot.audit.AuditTarget
import gg.aquatic.bot.audit.AuditTargetKind
import gg.aquatic.bot.audit.Snapshot
import gg.aquatic.bot.audit.SubjectTable
import gg.aquatic.bot.audit.Subjects
import gg.aquatic.bot.config.TicketConfig
import gg.aquatic.bot.persistence.Database
import gg.aquatic.bot.product.ProductStatus
import gg.aquatic.bot.product.ProductTable
import gg.aquatic.bot.punishment.PunishmentStore
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Tickets and every change to them. The limit on open tickets holds under concurrent opens because [open] locks the
 * opener's subject row before it counts. A write that finds the ticket in another state changes nothing, so a second
 * click or a job racing a button never acts twice.
 */
class TicketStore(
    private val database: Database,
    private val priority: SupportPriority,
    private val punishments: PunishmentStore,
    private val maxOpen: Int = TicketConfig.DEFAULT_MAX_OPEN,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** Check the ban before resolving the subject so a refused request cannot relink an erased member. */
    suspend fun open(ticket: NewTicket): OpenResult = database.transaction {
        if (punishments.ticketBanned(this, ticket.openerDiscordId, ticket.productId)) return@transaction OpenResult.Banned
        val subject = Subjects.idOf(this, ticket.openerDiscordId)
        check(SubjectTable.selectAll().where { SubjectTable.id eq subject }.forUpdate().toList().size == 1) { "Subject $subject vanished" }
        val active = TicketTable.selectAll()
            .where { (TicketTable.openerSubject eq subject) and (TicketTable.status inList ACTIVE) }
            .count()
        if (active >= maxOpen) return@transaction OpenResult.LimitReached(maxOpen)
        val now = clock.instant()
        val ranked = priority.of(this, ticket.openerDiscordId, ticket.productId, now)
        val id = TicketTable.insert {
            it[openerSubject] = subject
            it[productId] = ticket.productId
            it[status] = TicketStatus.PENDING.name
            it[TicketTable.priority] = ranked.priority.name
            it[licenseInactive] = ranked.licenseInactive
            it[mcVersion] = ticket.mcVersion
            it[serverSoftware] = ticket.serverSoftware
            it[pluginVersion] = ticket.pluginVersion
            it[logLink] = ticket.logLink
            it[openedAt] = now.utc()
            it[lastActivityAt] = now.utc()
        }[TicketTable.id]
        OpenResult.Opened(checkNotNull(load(id)) { "Ticket $id vanished inside its own transaction" })
    }

    /** Binds the thread to a PENDING ticket and opens it; null when the ticket is no longer PENDING. */
    suspend fun attachThread(ticketId: Long, threadId: Long): Ticket? = database.transaction {
        val now = clock.instant().utc()
        val changed = TicketTable.update({ (TicketTable.id eq ticketId) and (TicketTable.status eq TicketStatus.PENDING.name) }) {
            it[TicketTable.threadId] = threadId
            it[status] = TicketStatus.OPEN.name
            it[lastActivityAt] = now
        }
        if (changed == 0) null else load(ticketId)
    }

    /** Removes a ticket whose thread could not be created; an OPEN or CLOSED ticket is never removed. */
    suspend fun discard(ticketId: Long): Boolean = database.transaction {
        TicketTable.deleteWhere { (id eq ticketId) and (status eq TicketStatus.PENDING.name) } > 0
    }

    /** Removes PENDING tickets older than [age], left behind by a crash between the row and its thread. */
    suspend fun discardStalePending(age: Duration): Int = database.transaction {
        val before = clock.instant().minus(age).utc()
        TicketTable.deleteWhere { (status eq TicketStatus.PENDING.name) and (openedAt less before) }
    }

    suspend fun find(ticketId: Long): Ticket? = database.transaction { load(ticketId) }

    suspend fun byThread(threadId: Long): Ticket? = database.transaction {
        selectTickets().where { TicketTable.threadId eq threadId }.singleOrNull()?.toTicket()
    }

    internal suspend fun configTarget(threadId: Long): Pair<String, String>? = database.transaction {
        (TicketTable innerJoin ProductTable).selectAll().where {
            (TicketTable.threadId eq threadId) and (TicketTable.status eq TicketStatus.OPEN.name) and
                (ProductTable.status eq ProductStatus.ACTIVE.name)
        }.singleOrNull()?.let { it[ProductTable.slug] to it[TicketTable.pluginVersion] }
    }

    fun claim(scope: AuditScope, ticketId: Long, staffDiscordId: Long): TicketChange = scope.tx.run {
        val current = lock(ticketId)
        if (current == null) {
            scope.noChange()
            return@run TicketChange.Missing
        }
        if (current.status != TicketStatus.OPEN || current.claimedBySubject != null) {
            scope.noChange()
            return@run TicketChange.Unchanged(current)
        }
        val staff = Subjects.idOf(this, staffDiscordId)
        TicketTable.update({ TicketTable.id eq ticketId }) {
            it[claimedBySubject] = staff
            it[claimedAt] = clock.instant().utc()
        }
        scope.record(CLAIM, target(current), after = Snapshot(mapOf("ticket" to ticketId.toString())), affected = current.openerDiscordId)
        TicketChange.Changed(checkNotNull(load(ticketId)) { "Ticket $ticketId vanished inside its own transaction" })
    }

    /**
     * [closedByDiscordId] is the staff member who closed it, null when the bot did. The transcript is owed from here on.
     * With [inactiveCloseHours] the close is for inactivity and holds only while the locked row still carries a warning
     * at least that old, so a message that arrived after the job chose the ticket keeps it open.
     */
    fun close(scope: AuditScope, ticketId: Long, closedByDiscordId: Long?, kind: CloseKind, inactiveCloseHours: Int? = null): TicketChange = scope.tx.run {
        val current = lock(ticketId)
        if (current == null) {
            scope.noChange()
            return@run TicketChange.Missing
        }
        val warnedBefore = inactiveCloseHours?.let { clock.instant().minus(Duration.ofHours(it.toLong())) }
        val answered = warnedBefore != null && current.warnedAt?.let { it <= warnedBefore } != true
        if (current.status != TicketStatus.OPEN || answered) {
            scope.noChange()
            return@run TicketChange.Unchanged(current)
        }
        val closer = closedByDiscordId?.let { Subjects.idOf(this, it) }
        TicketTable.update({ TicketTable.id eq ticketId }) {
            it[status] = TicketStatus.CLOSED.name
            it[closedAt] = clock.instant().utc()
            it[closedBySubject] = closer
            it[closeKind] = kind.name
            it[transcriptState] = TranscriptState.PENDING.name
        }
        scope.record(
            CLOSE,
            target(current),
            after = Snapshot(mapOf("ticket" to ticketId.toString(), "kind" to kind.name)),
            affected = current.openerDiscordId,
        )
        TicketChange.Changed(checkNotNull(load(ticketId)) { "Ticket $ticketId vanished inside its own transaction" })
    }

    /**
     * A message in an OPEN ticket's thread counts as activity and clears a warning. Only a staff message sets the
     * first-reply time. Answers whether the thread belongs to an OPEN ticket.
     */
    suspend fun touch(threadId: Long, authorIsStaff: Boolean, at: Instant = clock.instant()): Boolean = database.transaction {
        val moment = at.utc()
        val inThread = (TicketTable.threadId eq threadId) and (TicketTable.status eq TicketStatus.OPEN.name)
        val touched = TicketTable.update({ inThread }) {
            it[lastActivityAt] = moment
            it[warnedAt] = null
        }
        if (touched > 0 && authorIsStaff) {
            TicketTable.update({ inThread and TicketTable.firstStaffReplyAt.isNull() }) { it[firstStaffReplyAt] = moment }
        }
        touched > 0
    }

    /**
     * Marks the inactivity warning as sent; false when the ticket is not OPEN, was already warned, or, when
     * [seenActivity] is given, has had activity since that moment. The caller posts the warning only on true.
     */
    suspend fun warn(ticketId: Long, seenActivity: Instant? = null, at: Instant = clock.instant()): Boolean = database.transaction {
        val unchanged = seenActivity?.let { TicketTable.lastActivityAt eq it.utc() } ?: Op.TRUE
        TicketTable.update({
            (TicketTable.id eq ticketId) and (TicketTable.status eq TicketStatus.OPEN.name) and TicketTable.warnedAt.isNull() and unchanged
        }) { it[warnedAt] = at.utc() } > 0
    }

    /** Takes back a warning whose message could not be posted, so the ticket is not closed on a warning nobody saw. */
    suspend fun unwarn(ticketId: Long, seenActivity: Instant): Boolean = database.transaction {
        TicketTable.update({
            (TicketTable.id eq ticketId) and TicketTable.warnedAt.isNotNull() and (TicketTable.lastActivityAt eq seenActivity.utc())
        }) { it[warnedAt] = null } > 0
    }

    /** Removes a ticket whose opening message could not be posted; one a staff member already claimed or closed stays. */
    suspend fun abandon(ticketId: Long): Boolean = database.transaction {
        TicketTable.deleteWhere {
            (id eq ticketId) and (status eq TicketStatus.OPEN.name) and claimedBySubject.isNull()
        } > 0
    }

    /** Stores the opener's rating once; the ticket must be CLOSED and [raterDiscordId] its opener. */
    suspend fun rate(ticketId: Long, raterDiscordId: Long, rating: Int): RatingOutcome = database.transaction {
        if (rating !in MIN_RATING..MAX_RATING) return@transaction RatingOutcome.Refused
        val current = lock(ticketId) ?: return@transaction RatingOutcome.Refused
        if (current.status != TicketStatus.CLOSED || current.openerDiscordId != raterDiscordId) return@transaction RatingOutcome.Refused
        if (current.rating != null) return@transaction RatingOutcome.AlreadyRated
        TicketTable.update({ (TicketTable.id eq ticketId) and TicketTable.rating.isNull() }) {
            it[TicketTable.rating] = rating.toShort()
            it[ratedAt] = clock.instant().utc()
        }
        RatingOutcome.Rated
    }

    /** OPEN tickets idle for at least [warnHours] and not yet warned, oldest first. */
    suspend fun dueForWarning(warnHours: Int): List<Ticket> = database.transaction {
        val idleSince = clock.instant().minus(Duration.ofHours(warnHours.toLong())).utc()
        selectTickets()
            .where { (TicketTable.status eq TicketStatus.OPEN.name) and TicketTable.warnedAt.isNull() and (TicketTable.lastActivityAt lessEq idleSince) }
            .orderBy(TicketTable.lastActivityAt, SortOrder.ASC).limit(BATCH).map { it.toTicket() }
    }

    /** OPEN tickets warned at least [closeHours] ago; any message from a person in the thread clears the warning, so none came since. */
    suspend fun dueForClose(closeHours: Int): List<Ticket> = database.transaction {
        val warnedBefore = clock.instant().minus(Duration.ofHours(closeHours.toLong())).utc()
        selectTickets()
            .where { (TicketTable.status eq TicketStatus.OPEN.name) and TicketTable.warnedAt.isNotNull() and (TicketTable.warnedAt lessEq warnedBefore) }
            .orderBy(TicketTable.warnedAt, SortOrder.ASC).limit(BATCH).map { it.toTicket() }
    }

    /**
     * CLOSED tickets whose transcript is still owed, for the job that finishes what a crash interrupted. A ticket closed
     * less than [grace] ago is left out: the close that just committed is still delivering its own transcript.
     */
    suspend fun pendingTranscripts(grace: Duration = Duration.ZERO): List<Ticket> = database.transaction {
        val closedBefore = clock.instant().minus(grace).utc()
        selectTickets()
            .where {
                (TicketTable.status eq TicketStatus.CLOSED.name) and
                    (TicketTable.transcriptState eq TranscriptState.PENDING.name) and
                    (TicketTable.closedAt lessEq closedBefore)
            }
            .orderBy(TicketTable.id, SortOrder.ASC).limit(BATCH).map { it.toTicket() }
    }

    /** Figures for the tickets opened, claimed or closed since [since]; a PENDING ticket is not a ticket yet. */
    suspend fun stats(since: Instant): TicketStats = database.transaction {
        val from = since.utc()
        val opened = TicketTable.selectAll()
            .where { (TicketTable.status neq TicketStatus.PENDING.name) and (TicketTable.openedAt greaterEq from) }
            .toList()
        val closed = TicketTable.selectAll().where { TicketTable.closedAt greaterEq from }.toList()
        val claimed = TicketTable.selectAll().where { TicketTable.claimedAt greaterEq from }.toList()
        val replies = opened.mapNotNull { row ->
            row[TicketTable.firstStaffReplyAt]?.let { Duration.between(row[TicketTable.openedAt], it).toMillis() }
        }.sorted()
        val claimedBy = claimed.groupingBy { it[TicketTable.claimedBySubject] }.eachCount()
        val closedBy = closed.filter { it[TicketTable.closeKind] == CloseKind.STAFF.name }
            .groupingBy { it[TicketTable.closedBySubject] }.eachCount()
        val subjects = (claimedBy.keys + closedBy.keys).filterNotNull()
        val discordIds = if (subjects.isEmpty()) emptyMap() else SubjectTable.selectAll()
            .where { SubjectTable.id inList subjects }
            .associate { it[SubjectTable.id] to it[SubjectTable.discordUserId] }
        val staff = (claimedBy.keys + closedBy.keys).filterNotNull().sorted().map { subject ->
            StaffTicketCount(discordIds[subject], claimedBy[subject] ?: 0, closedBy[subject] ?: 0)
        }
        TicketStats(
            opened = opened.size,
            closed = closed.size,
            medianFirstReply = percentile(replies, MEDIAN)?.let(Duration::ofMillis),
            p90FirstReply = percentile(replies, P90)?.let(Duration::ofMillis),
            staff = staff,
        )
    }

    private fun load(ticketId: Long): Ticket? =
        selectTickets().where { TicketTable.id eq ticketId }.singleOrNull()?.toTicket()

    /** Locks the ticket row alone, never the subject it joins: [open] locks subject then inserts, so the order is the same everywhere. */
    private fun lock(ticketId: Long): Ticket? {
        if (TicketTable.selectAll().where { TicketTable.id eq ticketId }.forUpdate().toList().isEmpty()) return null
        return load(ticketId)
    }

    private fun target(ticket: Ticket) = AuditTarget(AuditTargetKind.USER, ticket.openerSubject)

    private fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)

    internal companion object {
        const val BATCH = 50
        const val MIN_RATING = 1
        const val MAX_RATING = 5
        const val MEDIAN = 0.5
        const val P90 = 0.9
        val ACTIVE = listOf(TicketStatus.PENDING.name, TicketStatus.OPEN.name)
        val CLAIM = AuditAction("ticket.claim")
        val CLOSE = AuditAction("ticket.close")
        private val CLAIMER = SubjectTable.alias("claimer")

        /**
         * The newest [limit] tickets [discordUserId] opened, newest first, read in the caller's transaction. It joins the
         * subject and never creates one, so asking about a member the bot has not seen yet writes nothing. It reads the
         * table whether or not the ticket module is on.
         */
        fun recentOf(tx: JdbcTransaction, discordUserId: Long, limit: Int): List<Ticket> = tx.run {
            selectTickets()
                .where { SubjectTable.discordUserId eq discordUserId }
                .orderBy(TicketTable.openedAt, SortOrder.DESC)
                .orderBy(TicketTable.id, SortOrder.DESC)
                .limit(limit)
                .map { it.toTicket() }
        }

        /**
         * The staff queue: tickets in [TicketQueueFilter.state] newest first, ids below [before], at most [limit] rows,
         * read in the caller's transaction. PENDING tickets are never listed. It selects ids, times and Discord ids only,
         * so no message, transcript or log link leaves the table.
         */
        fun queuePage(tx: JdbcTransaction, filter: TicketQueueFilter, before: Long?, limit: Int): List<QueueRow> {
            val query = queueQuery(tx, filter, before, limit) ?: return emptyList()
            return tx.run {
                query.map { row ->
                    QueueRow(
                        id = row[TicketTable.id],
                        state = TicketStatus.valueOf(row[TicketTable.status]),
                        productId = row[TicketTable.productId],
                        categoryId = row[ProductTable.ticketCategoryId],
                        openedAt = row[TicketTable.openedAt].toInstant(),
                        lastActivityAt = row[TicketTable.lastActivityAt].toInstant(),
                        threadId = row[TicketTable.threadId],
                        openerDiscordId = row[SubjectTable.discordUserId],
                        claimerDiscordId = row[CLAIMER[SubjectTable.discordUserId]],
                        claimed = row[TicketTable.claimedBySubject] != null,
                    )
                }
            }
        }

        /**
         * The statement behind [queuePage], or null when the filter cannot match anything (an assignee the bot has never seen,
         * a category or product pair no product satisfies, an opener unknown or erased). A category and an assignee are resolved to product and subject ids
         * first, so every filter lands on `tickets_status_product` or `tickets_status_claimer`; only `olderThan` is not indexed
         * and walks the ids of its state newest first until the page fills. A ticket id is the primary key; an opener is
         * indexed by `tickets_open_by_opener` on open tickets and by `tickets_opener_newest` (V28) on every state. A category of
         * several products, and a product or assignee over both states of `any`, read the newest [limit] ids of each
         * status and product ([idStreams]) and the page is those ids' rows, so the cost is that many index reads.
         * The caller passes its page size plus one, so that is the page size plus one entry per stream.
         */
        fun queueQuery(tx: JdbcTransaction, filter: TicketQueueFilter, before: Long?, limit: Int): Query? =
            tx.run {
                val inCategory = filter.categoryId?.let { category ->
                    ProductTable.select(ProductTable.id).where { ProductTable.ticketCategoryId eq category }
                        .map { it[ProductTable.id] }.toSet()
                }
                val products = when {
                    inCategory == null -> filter.productId?.let { setOf(it) }
                    filter.productId == null -> inCategory
                    else -> inCategory.intersect(setOf(filter.productId))
                }
                if (products != null && products.isEmpty()) return@run null
                val claimerSubject = filter.assigneeId?.let { discordId ->
                    SubjectTable.select(SubjectTable.id).where { SubjectTable.discordUserId eq discordId }
                        .singleOrNull()?.get(SubjectTable.id) ?: return@run null
                }
                val openerSubject = filter.openerId?.let { discordId ->
                    SubjectTable.select(SubjectTable.id).where { SubjectTable.discordUserId eq discordId }
                        .singleOrNull()?.get(SubjectTable.id) ?: return@run null
                }
                val statuses = filter.state.statuses.map { it.name }
                val streamed = statuses.size > 1 && (products != null || claimerSubject != null) || products != null && products.size > 1
                val conditions = mutableListOf<Op<Boolean>>()
                filter.ticketId?.let { conditions += TicketTable.id eq it }
                openerSubject?.let { conditions += TicketTable.openerSubject eq it }
                claimerSubject?.let { conditions += TicketTable.claimedBySubject eq it }
                filter.openedBefore?.let { conditions += TicketTable.openedAt less it.utc() }
                before?.let { conditions += TicketTable.id less it }
                if (streamed) {
                    val newest = idStreams(conditions, statuses, products, limit).flatMap { stream -> stream.map { it[TicketTable.id] } }
                        .sortedDescending().take(limit)
                    if (newest.isEmpty()) return@run null
                    conditions += TicketTable.id inList newest
                } else {
                    conditions += TicketTable.status inList statuses
                    products?.let { conditions += TicketTable.productId eq it.first() }
                }
                TicketTable
                    .join(SubjectTable, JoinType.INNER, TicketTable.openerSubject, SubjectTable.id)
                    .join(CLAIMER, JoinType.LEFT, TicketTable.claimedBySubject, CLAIMER[SubjectTable.id])
                    .join(ProductTable, JoinType.INNER, TicketTable.productId, ProductTable.id)
                    .select(
                        TicketTable.id, TicketTable.status, TicketTable.productId, ProductTable.ticketCategoryId, TicketTable.openedAt,
                        TicketTable.lastActivityAt, TicketTable.threadId, SubjectTable.discordUserId, TicketTable.claimedBySubject,
                        CLAIMER[SubjectTable.discordUserId],
                    )
                    .where(conditions.reduce { all, next -> all and next })
                    .orderBy(TicketTable.id, SortOrder.DESC)
                    .limit(limit)
            }

        /**
         * One statement per status and product, each the [limit] newest matching ids on `tickets_status_product` (or
         * `tickets_status_claimer` without products): those indexes lead with the status and cannot give one id-ordered stream
         * across statuses or products, and a plain `IN (...)` would be planned as a walk of the primary key that reads every
         * closed ticket of other products on the way.
         */
        fun idStreams(conditions: List<Op<Boolean>>, statuses: List<String>, products: Set<Long>?, limit: Int): List<Query> =
            statuses.flatMap { status ->
                (products ?: setOf(null)).map { product ->
                    val scope = product?.let { (TicketTable.status eq status) and (TicketTable.productId eq it) } ?: (TicketTable.status eq status)
                    TicketTable.select(TicketTable.id)
                        .where(conditions.fold(scope) { all, next -> all and next })
                        .orderBy(TicketTable.id, SortOrder.DESC)
                        .limit(limit)
                }
            }

        private fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)

        private fun selectTickets() = TicketTable.join(SubjectTable, JoinType.INNER, TicketTable.openerSubject, SubjectTable.id).selectAll()

        private fun ResultRow.toTicket() = Ticket(
            id = this[TicketTable.id],
            openerSubject = this[TicketTable.openerSubject],
            openerDiscordId = this[SubjectTable.discordUserId],
            productId = this[TicketTable.productId],
            threadId = this[TicketTable.threadId],
            status = TicketStatus.valueOf(this[TicketTable.status]),
            priority = TicketPriority.valueOf(this[TicketTable.priority]),
            licenseInactive = this[TicketTable.licenseInactive],
            mcVersion = this[TicketTable.mcVersion],
            serverSoftware = this[TicketTable.serverSoftware],
            pluginVersion = this[TicketTable.pluginVersion],
            logLink = this[TicketTable.logLink],
            openedAt = this[TicketTable.openedAt].toInstant(),
            lastActivityAt = this[TicketTable.lastActivityAt].toInstant(),
            warnedAt = this[TicketTable.warnedAt]?.toInstant(),
            claimedBySubject = this[TicketTable.claimedBySubject],
            claimedAt = this[TicketTable.claimedAt]?.toInstant(),
            firstStaffReplyAt = this[TicketTable.firstStaffReplyAt]?.toInstant(),
            closedAt = this[TicketTable.closedAt]?.toInstant(),
            closedBySubject = this[TicketTable.closedBySubject],
            closeKind = this[TicketTable.closeKind]?.let(CloseKind::valueOf),
            transcriptState = TranscriptState.valueOf(this[TicketTable.transcriptState]),
            rating = this[TicketTable.rating]?.toInt(),
        )

        /** Linear interpolation between the closest ranks, so an even count has the mean of its middle pair as median. */
        fun percentile(sorted: List<Long>, fraction: Double): Long? {
            if (sorted.isEmpty()) return null
            val position = fraction * (sorted.size - 1)
            val lower = position.toInt()
            val upper = minOf(lower + 1, sorted.size - 1)
            return Math.round(sorted[lower] + (sorted[upper] - sorted[lower]) * (position - lower))
        }
    }
}
