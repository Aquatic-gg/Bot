package gg.aquatic.bot.analysis.config

import gg.aquatic.bot.analysis.AnalysisInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path

class ConfigValidator(
    root: Path = Path.of("/app/schemas"),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val bundles = SchemaBundles(root)

    suspend fun validate(slug: String, version: String, path: String?, input: AnalysisInput): String {
        if (input.incomplete) return "The YAML was cut short. Send a smaller, complete file with shorter lines."
        val config = try {
            YamlInput.parse(input)
        } catch (e: RuntimeException) {
            if (e is CancellationException) throw e
            return "Send one valid UTF-8 YAML document up to 128 KiB and 24 levels, without duplicate keys, anchors or tags."
        }

        return try {
            val schema = withContext(io) { bundles.select(slug, version, path) }
                ?: return "No unique schema found. Check the product, exact version and relative config path."
            ConfigCheck(schema).reply(config).take(1500)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Parser and archive exception messages can contain submitted text or local paths.
            "I cannot check this schema. Check the product, version and path, or ask staff to verify the schema bundle."
        }
    }
}
