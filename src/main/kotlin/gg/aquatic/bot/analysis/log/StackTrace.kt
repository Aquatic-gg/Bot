package gg.aquatic.bot.analysis.log

/**
 * One exception from a log: the outermost [exception] and the last "Caused by" as [rootCause]. [frames] are the root
 * cause's frames and [firstNonJdkFrame] the first of them outside the JDK, which is usually the code at fault.
 */
data class StackTrace(
    val exception: String,
    val message: String?,
    val rootCause: String,
    val rootCauseMessage: String?,
    val frames: List<String>,
    val firstNonJdkFrame: String?,
)
