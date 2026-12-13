package gg.aquatic.bot.faq

import gg.aquatic.bot.product.ProductRules
import gg.aquatic.bot.product.Validation
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Reads one FAQ file: `---`, the `product` and `question` keys, `---`, then the answer. */
internal object FaqParser {
    const val MAX_QUESTION = 100
    const val MAX_ANSWER = 1700

    private val ID = Regex("[a-z0-9][a-z0-9-]{1,62}[a-z0-9]")
    private val MENTION = Regex("@everyone|@here|<@", RegexOption.IGNORE_CASE)
    private const val FENCE = "---"
    private const val BOM = '﻿'
    private val KEYS = setOf("product", "question")

    fun parse(fileName: String, bytes: ByteArray): FaqParse {
        fun invalid(reason: String) = FaqParse.Invalid(fileName, reason)

        if (!fileName.endsWith(".md")) return invalid("the file name must end with .md")
        val id = fileName.removeSuffix(".md")
        if (!ID.matches(id)) {
            return invalid("the id (file name without .md) must be 3 to 64 characters: lower-case letters, digits and dashes, not starting or ending with a dash")
        }

        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return invalid("the file is not valid UTF-8")
        }.removePrefix(BOM.toString()).replace("\r\n", "\n").replace('\r', '\n')

        val lines = text.split('\n')
        if (lines.first().trimEnd() != FENCE) return invalid("the file must start with a $FENCE front matter line")
        val close = lines.drop(1).indexOfFirst { it.trimEnd() == FENCE }
        if (close < 0) return invalid("the front matter is not closed by a $FENCE line")

        val fields = HashMap<String, String>()
        for (line in lines.subList(1, close + 1)) {
            if (line.isBlank()) continue
            val colon = line.indexOf(':')
            if (colon < 0) return invalid("front matter line has no key: \"${line.take(40)}\"")
            val key = line.substring(0, colon).trim()
            if (key !in KEYS) return invalid("unknown front matter key \"${key.take(40)}\"")
            if (fields.put(key, line.substring(colon + 1).trim()) != null) return invalid("duplicate front matter key \"$key\"")
        }

        val product = fields["product"] ?: return invalid("missing front matter key \"product\"")
        val question = fields["question"] ?: return invalid("missing front matter key \"question\"")
        val answer = lines.drop(close + 2).joinToString("\n").trim()

        if (product != FaqEntry.GENERAL && ProductRules.slug(product) is Validation.Invalid) {
            return invalid("the product must be \"${FaqEntry.GENERAL}\" or a product slug of 2 to 32 lower-case letters, digits and dashes")
        }
        if (question.isEmpty() || question.length > MAX_QUESTION) return invalid("the question must be 1 to $MAX_QUESTION characters")
        if (question.any(Character::isISOControl)) return invalid("the question must be one line without control characters")
        if (answer.isEmpty()) return invalid("the answer is empty")
        if (answer.length > MAX_ANSWER) return invalid("the answer is longer than $MAX_ANSWER characters")
        if (MENTION.containsMatchIn(question) || MENTION.containsMatchIn(answer)) {
            return invalid("the question and answer must not contain @everyone, @here or a <@ mention")
        }
        return FaqParse.Valid(FaqEntry(id, product, question, answer))
    }
}
