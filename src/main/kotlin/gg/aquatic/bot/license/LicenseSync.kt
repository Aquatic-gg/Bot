package gg.aquatic.bot.license

import gg.aquatic.bot.audit.AuditScope
import java.time.Instant

/**
 * Where a marketplace's view of a license meets ours. A marketplace integration reports what the marketplace says inside
 * its own audited write and calls [apply]; it never writes license rows itself. A license staff have suspended or revoked
 * is locked: no report changes it.
 */
class LicenseSync(
    private val licenses: LicenseStore,
    private val cascade: LicenseCascade,
) {
    /**
     * Brings [licenseId] to the [reportedStatus] and [reportedExpiry] the marketplace reports; a null expiry means the
     * license does not expire. A revoked or refunded report ends the license like a staff revocation does, with the same
     * cascade to its subusers, but leaves it open to a later report.
     */
    fun apply(scope: AuditScope, licenseId: Long, reportedStatus: LicenseStatus, reportedExpiry: Instant?): SyncResult {
        val current = licenses.lock(scope, licenseId)
        if (current == null) {
            scope.noChange()
            return SyncResult.Missing
        }
        if (current.staffSuspended) {
            scope.noChange()
            return SyncResult.Locked
        }
        val status = licenses.setStatus(scope, licenseId, reportedStatus)
        val expiry = licenses.setExpiry(scope, licenseId, reportedExpiry)
        val changed = status is LicenseChange.Changed || expiry is LicenseChange.Changed
        if (status is LicenseChange.Changed && reportedStatus != LicenseStatus.ACTIVE) cascade.end(scope, current)
        if (!changed) scope.noChange()
        return if (changed) SyncResult.Applied else SyncResult.NoChange
    }
}
