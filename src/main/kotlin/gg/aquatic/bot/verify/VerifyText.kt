package gg.aquatic.bot.verify

import gg.aquatic.bot.product.Marketplace
import java.time.Duration

/**
 * A refused claim never discloses another member's identity or whether a record was erased.
 */
object VerifyText {
    const val NOT_AVAILABLE = "Verification is not available right now. Please ask a staff member."
    const val NOT_IN_SERVER = "This command only works in the server."
    const val BUSY = "Your previous check is still running. Please wait for it to finish."
    const val TABLE_FULL = "Verification is busy right now. Please try again later."
    const val NO_MATCH = "No active purchase was found for those details. Check them and try again."
    const val ALREADY_LINKED = "That purchase is already linked to your account."
    const val CLAIMED = "That purchase cannot be claimed again. Please contact staff if you need help."
    const val BLACKLISTED = "This purchase cannot be verified. Please contact staff."
    const val VOXEL_PRODUCT = "Choose one listed Voxel.shop product in /verify purchase. If yours is missing, use /verify manual."
    const val VOXEL_RETRY = "Could not verify this request. Retry /verify purchase or use /verify manual for staff help."
    const val PROVIDER_DOWN = "The marketplace could not be reached. Please try again in a few minutes."
    const val UNKNOWN_PRODUCT = "That product is not available for verification. Pick one from the list."
    const val INVALID_PROOF = "The proof must be a PNG, JPEG, WebP or PDF file of up to 8 MiB uploaded to Discord."
    const val INVALID_PAYMENT = "That buyer id is not valid. Use the number your marketplace profile shows, or leave it out."
    const val NO_BUYER_ID = "This marketplace takes no buyer id for that product. Leave it out and put what staff need in the note."
    const val ALREADY_PENDING = "You already have a request for that product waiting for staff."
    const val TOO_MANY_PENDING = "You already have several requests waiting for staff. Please wait for a decision."
    const val STAFF_UNREACHABLE = "Staff could not be reached right now. Please try again later."
    const val NOT_STAFF = "Only staff can decide a verification request."
    const val OWN_REQUEST = "You cannot decide your own request."
    const val MISSING_REVIEW = "That request no longer exists."
    const val ALREADY_DECIDED = "That request was already decided."
    const val DECISION_CLAIMED = "Another member already holds that payment, so it cannot be approved for this one."
    const val DECISION_BLACKLISTED = "The member or the payment is blacklisted, so the request cannot be approved."
    const val DECISION_UNKNOWN_PRODUCT = "The product of that request no longer exists."
    const val DECISION_DENIED = "The request was denied and the member was told."
    const val BAD_REASON = "The reason must be 3 to 500 characters."
    const val BAD_DURATION = "The duration must look like 12h, 30d or 4w, between an hour and 3650 days."

    fun modalTitle(marketplace: Marketplace) = "Verify your ${marketplace.displayName} purchase"

    fun submitted() = "Your request was sent to staff. You will get a message when it is decided."

    fun linked(products: List<String>) = "Verified. You now have access to ${products.joinToString(", ")}."

    fun lockedOut(wait: Duration) = "Too many failed attempts. Try again in ${waitText(wait)}."

    fun cooling(wait: Duration) = "Please wait ${waitText(wait)} before checking again."

    fun approved(alreadyHeld: Boolean) =
        if (alreadyHeld) "Approved. The member already had access, so no second license was created." else "Approved. The member now has access."

    fun waitText(wait: Duration): String {
        val seconds = wait.seconds.coerceAtLeast(1)
        return if (seconds < SECONDS_PER_MINUTE) "$seconds seconds" else "${(seconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE} minutes"
    }

    private const val SECONDS_PER_MINUTE = 60L
}
