package gg.aquatic.bot.marketplace.voxel

/** The latest update of a Voxel.shop resource as the marketplace states it; [version] and [releasedSeconds] are unvalidated. */
internal data class VoxelUpdate(val version: String, val releasedSeconds: Long?)
