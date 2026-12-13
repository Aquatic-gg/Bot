package gg.aquatic.bot.marketplace

import java.time.Duration

/** A provider call that is either a complete answer or says why it is not; an incomplete answer is never an [Ok] with fewer rows. */
sealed interface ProviderResult<out T> {
    data class Ok<out T>(val value: T) : ProviderResult<T>

    /** The marketplace did not accept the claim as a proof it knows. */
    data object InvalidClaim : ProviderResult<Nothing>

    /** The marketplace asked to wait [wait] before the next request. */
    data class RateLimited(val wait: Duration) : ProviderResult<Nothing>

    /**
     * The call failed for [reason], which carries no response body and no credential. [unreadable] says the marketplace
     * answered but a record or the page count of the answer could not be read, so asking about fewer purchases may succeed.
     */
    data class Failed(val reason: String, val unreadable: Boolean = false) : ProviderResult<Nothing>
}
