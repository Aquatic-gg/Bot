package gg.aquatic.bot.analysis.log

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StackTraceExtractorTest {
    @Test
    fun `a nested Caused by gives the last cause and the first frame outside the JDK`() {
        val lines = listOf(
            "[10:15:03 ERROR]: Error occurred while enabling ExampleCore v2.3.0 (Is it up to date?)",
            "java.lang.IllegalStateException: could not start",
            "\tat com.example.core.Starter.start(Starter.java:10) ~[ExampleCore.jar:?]",
            "Caused by: java.io.UncheckedIOException: cannot read data",
            "\tat com.example.core.Reader.read(Reader.java:20) ~[ExampleCore.jar:?]",
            "Caused by: java.nio.file.NoSuchFileException: plugins/ExampleCore/data.bin",
            "\tat java.base/sun.nio.fs.UnixException.translateToIOException(UnixException.java:92) ~[?:?]",
            "\tat java.base/java.nio.file.Files.newByteChannel(Files.java:380) ~[?:?]",
            "\tat com.example.core.Reader.open(Reader.java:33) ~[ExampleCore.jar:?]",
            "\t... 4 more",
            "[10:15:04 INFO]: next line",
        )
        val trace = StackTraceExtractor.extract(lines).single()
        assertEquals("java.lang.IllegalStateException", trace.exception)
        assertEquals("could not start", trace.message)
        assertEquals("java.nio.file.NoSuchFileException", trace.rootCause)
        assertEquals("plugins/ExampleCore/data.bin", trace.rootCauseMessage)
        assertEquals(3, trace.frames.size)
        assertEquals("com.example.core.Reader.open(Reader.java:33)", trace.firstNonJdkFrame)
    }

    @Test
    fun `a trace whose frames are all JDK frames names no code`() {
        val lines = listOf(
            "java.lang.OutOfMemoryError: Java heap space",
            "\tat java.base/java.util.Arrays.copyOf(Arrays.java:3537)",
        )
        assertNull(StackTraceExtractor.extract(lines).single().firstNonJdkFrame)
    }

    @Test
    fun `an exception line without frames is not a trace`() {
        assertEquals(emptyList(), StackTraceExtractor.extract(listOf("java.lang.OutOfMemoryError: Java heap space", "[10:15:04 INFO]: next")))
    }

    @Test
    fun `at most five traces are kept`() {
        val lines = (1..8).flatMap { listOf("java.lang.RuntimeException: failure $it", "\tat com.example.Code.run(Code.java:$it)") }
        val traces = StackTraceExtractor.extract(lines)
        assertEquals(5, traces.size)
        assertEquals("failure 1", traces.first().message)
        assertEquals("failure 5", traces.last().message)
    }

    @Test
    fun `at most thirty frames are kept per cause`() {
        val lines = listOf("java.lang.RuntimeException: deep") + (1..50).map { "\tat com.example.Code.run$it(Code.java:$it)" }
        val trace = StackTraceExtractor.extract(lines).single()
        assertEquals(30, trace.frames.size)
        assertEquals("com.example.Code.run30(Code.java:30)", trace.frames.last())
    }

    @Test
    fun `frames of a suppressed exception are not taken as the root cause`() {
        val lines = listOf(
            "java.lang.IllegalStateException: failed",
            "\tat com.example.Main.run(Main.java:5)",
            "\tSuppressed: java.lang.RuntimeException: close failed",
            "\t\tat com.example.Other.close(Other.java:9)",
        )
        assertEquals(listOf("com.example.Main.run(Main.java:5)"), StackTraceExtractor.extract(lines).single().frames)
    }
}
