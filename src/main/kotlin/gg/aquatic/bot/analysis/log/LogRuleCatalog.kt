package gg.aquatic.bot.analysis.log

import org.slf4j.LoggerFactory

/** The log rules, immutable once built, in index and file order. */
class LogRuleCatalog(rules: List<LogRule>) {
    val rules: List<LogRule> = rules.toList()
    private val byId: Map<String, LogRule> = this.rules.associateBy { it.id }

    /** The rule with exactly this id, or null. */
    fun find(id: String): LogRule? = byId[id]

    companion object {
        private const val INDEX = "index.txt"
        private const val DIRECTORY = "log-rules/"
        private val logger = LoggerFactory.getLogger(LogRuleCatalog::class.java)

        /** Loads the index and every file it lists through [read]; a file or rule that cannot be used is a problem, never a failure. */
        fun load(read: (String) -> ByteArray?): LogRuleLoad {
            val index = read(INDEX)
                ?: return LogRuleLoad(LogRuleCatalog(emptyList()), listOf(LogRuleParse.Invalid(INDEX, null, "the log rule index is missing")))
            val rules = ArrayList<LogRule>()
            val problems = ArrayList<LogRuleParse.Invalid>()
            val seenFiles = HashSet<String>()
            val ids = HashSet<String>()
            for (name in index.toString(Charsets.UTF_8).lines().map(String::trim).filter(String::isNotEmpty)) {
                if ('/' in name || '\\' in name || ".." in name) {
                    problems += LogRuleParse.Invalid(name, null, "the file name must be a plain <name>.yml name")
                    continue
                }
                if (!seenFiles.add(name.lowercase())) {
                    problems += LogRuleParse.Invalid(name, null, "the file is listed twice")
                    continue
                }
                val bytes = read(name)
                if (bytes == null) {
                    problems += LogRuleParse.Invalid(name, null, "the file is listed but missing")
                    continue
                }
                for (parsed in LogRuleParser.parse(name, bytes)) {
                    when (parsed) {
                        is LogRuleParse.Valid ->
                            if (ids.add(parsed.rule.id)) rules += parsed.rule
                            else problems += LogRuleParse.Invalid(name, parsed.rule.id, "the id is already used by a rule in another file")
                        is LogRuleParse.Invalid -> problems += parsed
                    }
                }
            }
            return LogRuleLoad(LogRuleCatalog(rules), problems)
        }

        /** Loads the rules bundled in the jar, without listing a directory. */
        fun loadFromClasspath(): LogRuleLoad = load { name ->
            LogRuleCatalog::class.java.classLoader.getResourceAsStream(DIRECTORY + name)?.use { it.readBytes() }
        }

        /** Loads the bundled rules and logs every problem and a summary; never fails. */
        fun fromClasspath(): LogRuleCatalog {
            val load = loadFromClasspath()
            for (problem in load.problems) {
                val message = "Log rule {}#{}: {}"
                if (problem.file == INDEX) logger.error(message, problem.file, problem.ruleId.orEmpty(), problem.reason)
                else logger.warn(message, problem.file, problem.ruleId.orEmpty(), problem.reason)
            }
            logger.info("Log rules loaded {} rules, {} invalid", load.catalog.rules.size, load.problems.size)
            return load.catalog
        }
    }
}
