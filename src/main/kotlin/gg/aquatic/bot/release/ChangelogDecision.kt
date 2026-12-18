package gg.aquatic.bot.release

/** What the announcer does with a claim now: post this text, or leave the claim pending without counting an attempt. */
internal sealed interface ChangelogDecision {
    data class Post(val title: String, val body: String, val url: String?) : ChangelogDecision

    /** [reason] carries no response body and no credential. */
    data class Wait(val reason: String) : ChangelogDecision
}
