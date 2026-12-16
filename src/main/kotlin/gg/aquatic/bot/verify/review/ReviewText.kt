package gg.aquatic.bot.verify.review

import gg.aquatic.bot.product.Marketplace

/** The words of the staff card and of the private messages a decision sends; every member-typed value reaches them already escaped. */
internal object ReviewText {
    fun cardTitle(reviewId: Long) = "Purchase verification #$reviewId"

    fun reminder(reviewId: Long) = "Reminder: ${cardTitle(reviewId)} is awaiting a staff decision."

    fun expired(reviewId: Long) = "${cardTitle(reviewId)} expired without a staff decision."

    fun dmExpired(reviewId: Long) = "${expired(reviewId)} Please try again with `/verify manual` and a fresh upload."

    fun cardBody(userId: Long, marketplace: Marketplace, productName: String) =
        "<@$userId> asks to be verified as a buyer of **$productName** on ${marketplace.name}."

    fun proofLine(proof: Proof) =
        "[${proof.name}](${proof.url}) (${proof.type}, ${proof.size} bytes)\nDiscord removes the link of an upload after a while; if it no longer opens, deny with that as the reason and ask for a new upload."

    fun flag(claimantId: Long, holderId: Long, marketplace: Marketplace, paymentRef: String) =
        "<@$claimantId> named ${marketplace.name} payment `$paymentRef`, which is already held by <@$holderId>."

    fun approved(staffId: Long, duration: String?) =
        "Approved by <@$staffId>" + (duration?.let { " until $it" } ?: "") + "."

    fun denied(staffId: Long, reason: String) = "Denied by <@$staffId>: $reason"

    fun dmApproved(productName: String) = "Staff checked your proof: you are verified as a buyer of $productName."

    fun dmDenied(productName: String, reason: String) = "Staff did not accept your proof for $productName: $reason"
}
