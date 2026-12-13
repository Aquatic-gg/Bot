package gg.aquatic.bot.staff.audit

import java.time.Instant

/**
 * One staff access event. [path] has no query string and no control characters, [detail] is a short reason code; neither
 * ever holds a token, code or secret. Build it through [of], which enforces that. [subjectId] is the Discord user id the
 * event is about when that is not the actor; it goes into the audit's affected subject, never into the free text.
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
) {
    override fun toString(): String =
        "StaffAuditEvent(at=$at, actorId=$actorId, roleIds=$roleIds, action=${action.key}, outcome=$outcome, " +
            "path=$path, detail=$detail, subjectId=$subjectId)"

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
        ): StaffAuditEvent = StaffAuditEvent(
            at, actorId, roleIds, action, outcome,
            clean(path.substringBefore('?'), MAX_PATH_LENGTH),
            clean(detail, MAX_DETAIL_LENGTH),
            subjectId,
        )

        private fun clean(value: String, max: Int): String = value.filterNot { it.isISOControl() }.take(max)
    }
}
