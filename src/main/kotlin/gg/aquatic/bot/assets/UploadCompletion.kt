package gg.aquatic.bot.assets

sealed interface UploadCompletion {
    /** [replaced] is the upload whose file this one superseded; its object is deleted only after every link to it has expired. */
    data class Completed(val asset: Asset, val replaced: AssetUpload?) : UploadCompletion

    data object Missing : UploadCompletion

    /** Already completed, superseded or failed: only one complete per upload succeeds. */
    data object NotPending : UploadCompletion

    /** The target's time ran out; the row stays pending for the maintenance job to fail and clean up. */
    data object Expired : UploadCompletion
}
