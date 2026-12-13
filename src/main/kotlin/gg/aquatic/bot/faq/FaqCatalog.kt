package gg.aquatic.bot.faq

import org.slf4j.LoggerFactory

/**
 * The FAQ entries, immutable once built. Ids are permanent: an id is never renamed or reused once released,
 * because other features refer to an entry by it through [find].
 */
class FaqCatalog(entries: List<FaqEntry>) {
    val entries: List<FaqEntry> = entries.toList()
    private val byId: Map<String, FaqEntry> = this.entries.associateBy { it.id }

    /** The entry with exactly this id, or null. */
    fun find(id: String): FaqEntry? = byId[id]

    /** The distinct product slugs that have entries, sorted. */
    fun products(): List<String> = entries.map { it.product }.distinct().sorted()

    companion object {
        private const val INDEX = "index.txt"
        private const val DIRECTORY = "faq/"
        private val logger = LoggerFactory.getLogger(FaqCatalog::class.java)

        /** Loads the index and every file it lists through [read]; a file that cannot be read or parsed is a problem, never a failure. */
        fun load(read: (String) -> ByteArray?): FaqLoad {
            val index = read(INDEX)
                ?: return FaqLoad(FaqCatalog(emptyList()), listOf(FaqParse.Invalid(INDEX, "the FAQ index is missing")))
            val entries = ArrayList<FaqEntry>()
            val problems = ArrayList<FaqParse.Invalid>()
            val seen = HashSet<String>()
            for (name in index.toString(Charsets.UTF_8).lines().map(String::trim).filter(String::isNotEmpty)) {
                if ('/' in name || '\\' in name || ".." in name) {
                    problems += FaqParse.Invalid(name, "the file name must be a plain <id>.md name")
                    continue
                }
                if (!seen.add(name.lowercase())) {
                    problems += FaqParse.Invalid(name, "the file is listed twice")
                    continue
                }
                val bytes = read(name)
                if (bytes == null) {
                    problems += FaqParse.Invalid(name, "the file is listed but missing")
                    continue
                }
                when (val parsed = FaqParser.parse(name, bytes)) {
                    is FaqParse.Valid -> entries += parsed.entry
                    is FaqParse.Invalid -> problems += parsed
                }
            }
            return FaqLoad(FaqCatalog(entries), problems)
        }

        /** Loads the entries bundled in the jar, without listing a directory. */
        fun loadFromClasspath(): FaqLoad = load { name ->
            FaqCatalog::class.java.classLoader.getResourceAsStream(DIRECTORY + name)?.use { it.readBytes() }
        }

        /** Loads the bundled entries and logs every problem and a summary; never fails. */
        fun fromClasspath(): FaqCatalog {
            val load = loadFromClasspath()
            for (problem in load.problems) {
                if (problem.file == INDEX) logger.error("FAQ {}: {}", problem.file, problem.reason)
                else logger.warn("FAQ {}: {}", problem.file, problem.reason)
            }
            logger.info("FAQ loaded {} entries, {} invalid", load.catalog.entries.size, load.problems.size)
            return load.catalog
        }
    }
}
