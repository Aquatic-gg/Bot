package gg.aquatic.bot.assets.storage

import java.util.UUID

/** Object keys are generated, never derived from anything a user typed. */
object ObjectKeys {
    fun forAsset(assetId: Long, random: UUID = UUID.randomUUID()): String = "assets/$assetId/$random"
}
