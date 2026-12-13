package gg.aquatic.bot.verify

import gg.aquatic.bot.product.Marketplace
import java.time.Duration

/**
 * Everything `/verify` says to a member or to staff in reply. No reply names another member: a claim that fails because
 * someone else holds the payment reads like any other refusal, and staff are told in their own channel instead.
 */
object VerifyText {
    const val NOT_AVAILABLE = "Verification is not available right now. Please ask a staff member."
    const val NOT_IN_SERVER = "This command only works in the server."
    const val BUSY = "Your previous check is still running. Please wait for it to finish."
    const val TABLE_FULL = "Verification is busy right now. Please try again later."
    const val NO_MATCH = "No active purchase was found for those details. Check them and try again."
    const val ALREADY_LINKED = "That purchase is already linked to your account."
    const val CLAIMED = "That purchase is linked to another account. Staff were told and will look into it."
    const val BLACKLISTED = "This purchase cannot be verified. Please contact staff."
    const val PROVIDER_DOWN = "The marketplace could not be reached. Please try again in a few minutes."
    const val UNKNOWN_PRODUCT = "That product is not available for verification. Pick one from the list."
    const val INVALID_PROOF = "The proof must be a PNG, JPEG, WebP or PDF file of up to 8 MiB uploaded to Discord."
    const val INVALID_PAYMENT = "That payment reference is not valid. Use the id exactly as the marketplace shows it."
    const val ALREADY_PENDING = "You already have a request for that product waiting for staff."
    const val TOO_MANY_PENDING = "You already have several requests waiting for staff. Please wait for a decision."
    const val STAFF_UNREACHABLE = "Staff could not be reached right now. Please try again later."
    const val FAILED = "Something went wrong. Please try again."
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

    private val NAMES = mapOf(Marketplace.BUILTBYBIT to "BuiltByBit", Marketplace.SPIGOTMC to "SpigotMC", Marketplace.POLYMART to "Polymart")

    fun marketplaceName(marketplace: Marketplace): String = NAMES.getValue(marketplace)

    fun modalTitle(marketplace: Marketplace) = "Verify your ${marketplaceName(marketplace)} purchase"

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
