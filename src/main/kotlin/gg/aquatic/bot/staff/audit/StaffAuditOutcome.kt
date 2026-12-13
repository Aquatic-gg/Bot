package gg.aquatic.bot.staff.audit

// FAILED has no producer here but stays: earlier rows may hold it and StaffAuditTrailIT records it.
enum class StaffAuditOutcome { SUCCEEDED, DENIED, FAILED }
