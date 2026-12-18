package gg.aquatic.bot.marketplace.version

import gg.aquatic.bot.marketplace.ProviderResult
import gg.aquatic.bot.marketplace.voxel.VoxelClient
import java.time.Clock

/** The latest version of a Voxel.shop resource; the request is public data and carries no API key. */
internal class VoxelVersionReader(
    private val client: VoxelClient,
    private val clock: Clock = Clock.systemUTC(),
) : VersionReader {
    override suspend fun latest(resourceId: String): VersionRead {
        if (!VoxelClient.ID.matches(resourceId)) return VersionRead.Failed("bad_resource")
        return when (val result = client.latestUpdate(resourceId)) {
            is ProviderResult.Ok -> VersionRead.of(result.value.version, result.value.releasedSeconds, clock.instant())
            is ProviderResult.RateLimited -> VersionRead.RateLimited(result.wait)
            is ProviderResult.Failed -> VersionRead.Failed(if (result.unreadable) VersionRead.MALFORMED else "unavailable")
            ProviderResult.InvalidClaim -> VersionRead.Failed("unavailable")
        }
    }
}
