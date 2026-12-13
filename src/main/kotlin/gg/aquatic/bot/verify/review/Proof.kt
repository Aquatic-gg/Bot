package gg.aquatic.bot.verify.review

/** The metadata of a member's proof upload that [ProofCheck] accepted; the file itself is never fetched or stored. */
data class Proof(val name: String, val type: String, val size: Int, val url: String)
