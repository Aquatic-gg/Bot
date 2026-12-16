package gg.aquatic.bot.staff.audit

import gg.aquatic.bot.audit.AccessSubjects
import java.time.Instant
import kotlin.time.TimeSource

/**
 * One staff access event. [path] has no query string and no control characters, [detail] is a short reason code; neither
 * ever holds a token, code or secret. [subjectId] identifies the lookup for in-memory listeners. [subjects] keeps
 * the pseudonyms seen at read time. A missing member mapping must not be created by an access log.
 */
class StaffAuditEvent private constructor(
    val at: Instant,
    val actorId: Long?,
    val roleIds: Set<Long>,
    val action: StaffAuditAction,
    val outcome: StaffAuditOutcome,
    val path: String,
    val detail: String,
    val subjectId: Long?,
    val subjects: AccessSubjects?,
) {
    internal val created = TimeSource.Monotonic.markNow()

    override fun toString(): String =
        "StaffAuditEvent(at=$at, action=${action.key}, outcome=$outcome, detail=$detail)"

    companion object {
        const val MAX_PATH_LENGTH = 200
        const val MAX_DETAIL_LENGTH = 100

        fun of(
            at: Instant,
            actorId: Long?,
            roleIds: Set<Long>,
            action: StaffAuditAction,
            outcome: StaffAuditOutcome,
            path: String,
            detail: String = "",
            subjectId: Long? = null,
            subjects: AccessSubjects? = null,
        ): StaffAuditEvent = StaffAuditEvent(
            at, actorId, roleIds, action, outcome,
            clean(path.substringBefore('?'), MAX_PATH_LENGTH),
            clean(detail, MAX_DETAIL_LENGTH),
            subjectId, subjects,
        )

        private fun clean(value: String, max: Int): String = value.filterNot { it.isISOControl() }.take(max)
    }
}
