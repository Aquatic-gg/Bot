package gg.aquatic.bot.staff.audit

/** Keys follow the `[a-z]+(\.[a-z_]+)+` pattern of the planned audit log, so a later writer only maps them. */
enum class StaffAuditAction(val key: String) {
    LOGIN("panel.login"),
    LOGIN_DENIED("panel.login_denied"),
    LOGOUT("panel.logout"),
    PERMISSION_DENIED("panel.permission_denied"),
    CSRF_REJECTED("panel.csrf_rejected"),
    ACTION("panel.action"),
    SESSION_REVOKED("panel.session_revoked"),
    SESSION_ENDED("panel.session_ended"),
    API_WRITE_REJECTED("api.write_rejected"),
    API_WRITE_DENIED("api.write_denied"),
    API_READ_REJECTED("api.read_rejected"),
    API_READ_DENIED("api.read_denied"),
    USER_LOOKUP("staff.user_lookup"),
    LICENSE_VIEW("staff.license_view"),
    PUNISHMENT_LIST("staff.punishment_list"),
    AUDIT_READ("staff.audit_read"),
}
