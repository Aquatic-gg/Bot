package gg.aquatic.bot.analysis

import gg.aquatic.bot.analysis.source.TextSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AnalysisRunnerTest {
    private val posts = mutableListOf<Pair<Long, String>>()
    private val fetched = mutableListOf<TextSource>()

    private val analyzer = object : Analyzer {
        override val name = "fake"
        override fun accepts(source: TextSource) = true
        override fun analyze(input: AnalysisInput, deadline: Deadline) =
            AnalysisResult(listOf(Fact("Software", "Paper 1.21.4")), emptyList())
    }

    private fun source(n: Int) = TextSource.Attachment("log$n.log", 10, "https://cdn.discordapp.com/attachments/1/$n/log$n.log")

    private fun TestScope.runner(fetch: suspend (TextSource) -> AnalysisInput?, post: suspend (Long, String) -> Unit = { id, text -> posts += id to text }) =
        AnalysisRunner(
            { source -> fetched += source; fetch(source) },
            listOf(analyzer), post, StandardTestDispatcher(testScheduler),
        )

    private fun text() = AnalysisInput("log.log", listOf("[10:00:00 INFO]: hello"), truncated = false)

    @Test
    fun `only log sources reach log analyzers in a mixed message with one bounded reply`() = runTest {
        val analyzed = mutableListOf<String>()
        val recording = object : Analyzer by analyzer {
            override fun analyze(input: AnalysisInput, deadline: Deadline): AnalysisResult {
                analyzed += input.name
                return analyzer.analyze(input, deadline)
            }
        }
        val runner = AnalysisRunner(
            fetch = { source -> AnalysisInput(source.label, listOf("private"), false) },
            analyzers = listOf(recording),
            post = { id, text -> posts += id to text },
            dispatcher = StandardTestDispatcher(testScheduler),
            validate = { threadId, input -> "$threadId/${input.name} requires a number " + "x".repeat(1400) },
        )
        val config = source(1).copy(name = "config.yml")
        runner.submit(7L, listOf(config, config.copy(name = "other.yaml"), source(2)))
        advanceUntilIdle()

        val answer = posts.single().second
        assertEquals(listOf("log2.log"), analyzed)
        assertContains(answer, "7/config.yml requires a number")
        assertContains(answer, "7/other.yaml requires a number")
        assertContains(answer, "Paper 1.21.4")
        assertTrue(answer.length <= 2_000)
        runner.stop()
    }

    @Test
    fun `an unreadable YAML attachment produces no log diagnosis or private filename`() = runTest {
        val runner = runner({ null })
        runner.submit(7L, listOf(source(1).copy(name = "private.yaml")))
        advanceUntilIdle()
        assertEquals("YAML #1: Could not read the YAML file.", posts.single().second)
        runner.stop()
    }

    @Test
    fun `a submit beyond sixteen running or waiting is dropped and posts nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val runner = runner({ gate.await(); text() })

        for (thread in 1L..17L) runner.submit(thread, listOf(source(thread.toInt())))
        runCurrent()
        assertEquals(2, fetched.size)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals((1L..16L).toSet(), posts.map { it.first }.toSet())
        assertEquals(16, posts.size)
        assertEquals(16, fetched.size)
    }

    @Test
    fun `one thread cannot take more than two places and another thread is still accepted`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val runner = runner({ gate.await(); text() })

        for (message in 1..10) runner.submit(1L, listOf(source(message)))
        runner.submit(2L, listOf(source(11)))
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(1L, 1L, 2L), posts.map { it.first }.sorted())
        runner.submit(1L, listOf(source(12)))
        advanceUntilIdle()
        assertEquals(4, posts.size)
    }

    @Test
    fun `a finished analysis frees its place for later submits`() = runTest {
        val runner = runner({ text() })

        for (round in 1..3) {
            for (thread in 1L..16L) runner.submit(thread, listOf(source(round)))
            advanceUntilIdle()
        }

        assertEquals(48, posts.size)
    }

    @Test
    fun `stop cancels what is in flight, nothing is posted after it and later submits do nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val runner = runner({ gate.await(); text() })
        runner.submit(1L, listOf(source(1)))
        runner.submit(2L, listOf(source(2)))
        runCurrent()
        assertEquals(2, fetched.size)

        runner.stop()
        gate.complete(Unit)
        runner.submit(3L, listOf(source(3)))
        advanceUntilIdle()

        assertTrue(posts.isEmpty(), posts.toString())
        assertEquals(2, fetched.size)
    }

    @Test
    fun `at most two analyses run at once`() = runTest {
        var running = 0
        var most = 0
        val runner = runner({
            running++
            most = maxOf(most, running)
            delay(100)
            running--
            text()
        })

        for (thread in 1L..6L) runner.submit(thread, listOf(source(thread.toInt())))
        advanceUntilIdle()

        assertEquals(2, most)
        assertEquals(6, posts.size)
    }

    @Test
    fun `a failing post is not thrown and the next analysis still answers`() = runTest {
        var attempts = 0
        val runner = runner({ text() }) { id, text ->
            if (attempts++ == 0) throw IllegalStateException("thread archived")
            posts += id to text
        }

        runner.submit(1L, listOf(source(1)))
        advanceUntilIdle()
        runner.submit(2L, listOf(source(2)))
        advanceUntilIdle()

        assertEquals(listOf(2L), posts.map { it.first })
    }

    @Test
    fun `a text that cannot be read is said in the reply, a pasted one is not`() = runTest {
        val runner = runner({ null })

        runner.submit(1L, listOf(source(1)))
        runner.submit(2L, listOf(TextSource.Pasted("[10:00:00 INFO]: a\n[10:00:01 INFO]: b\n[10:00:02 INFO]: c")))
        advanceUntilIdle()

        val answer = posts.single()
        assertEquals(1L, answer.first)
        assertContains(answer.second, "could not read log1.log")
    }

    @Test
    fun `a truncated text and a partial result are noted`() = runTest {
        val partial = object : Analyzer {
            override val name = "slow"
            override fun accepts(source: TextSource) = true
            override fun analyze(input: AnalysisInput, deadline: Deadline) = AnalysisResult(emptyList(), emptyList(), partial = true)
        }
        val runner = AnalysisRunner(
            { AnalysisInput("log.log", listOf("x"), truncated = true) }, listOf(partial),
            { id, text -> posts += id to text }, StandardTestDispatcher(testScheduler),
        )

        runner.submit(1L, listOf(source(1)))
        advanceUntilIdle()

        val answer = posts.single().second
        assertContains(answer, "only the first 2 MB were read")
        assertContains(answer, "analysis stopped after 2 s")
    }
}
