package gg.aquatic.bot.staff.audit

/** Keys follow the `[a-z]+(\.[a-z_]+)+` pattern of the planned audit log, so a later writer only maps them. */
enum class StaffAuditAction(val key: String) {
    API_WRITE_REJECTED("api.write_rejected"),
    API_WRITE_DENIED("api.write_denied"),
    API_READ_REJECTED("api.read_rejected"),
    API_READ_DENIED("api.read_denied"),
    TICKET_LIST("staff.ticket_list"),
    USER_LOOKUP("staff.user_lookup"),
    LICENSE_VIEW("staff.license_view"),
    PUNISHMENT_LIST("staff.punishment_list"),
    AUDIT_READ("staff.audit_read"),
    LISTING_VERSION_REFRESH("staff.listing_version_refresh"),
    REVIEW_LIST("staff.review_list"),
}
