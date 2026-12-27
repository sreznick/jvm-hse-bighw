package ru.hse.logs

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createFile
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir

class EngineTest {
    @TempDir
    lateinit var directory: Path

    private val out = ByteArrayOutputStream()
    private val err = ByteArrayOutputStream()

    @Test
    fun `counts records of a file without trailing newline`() {
        val log = logFile("""{"service":"b"}""" + "\n" + """{"service":"a"}""" + "\r\n" + """{"service":"b"}""")

        run(sources { file("log") { path = log } }, countServices)

        assertEquals(listOf("count\tservices\ta\t1", "count\tservices\tb\t2"), out.lines())
    }

    @Test
    fun `BEGIN and END run on empty input`() {
        val log = logFile("")
        val analyzers = analyzers {
            analyzer("a") {
                BEGIN { print("begin") }
                END { print("end") }
            }
        }

        run(sources { file("log") { path = log } }, analyzers)

        assertEquals(listOf("a\tbegin", "a\tend"), out.lines())
    }

    @Test
    fun `every analyzer gets every record in source order`() {
        val first = logFile((1..500).joinToString("\n") { """{"source":"first","n":$it}""" })
        val second = logFile((1..500).joinToString("\n") { """{"source":"second","n":$it}""" })
        val analyzers = analyzers {
            for (name in listOf("x", "y")) {
                analyzer(name) { on("all") action { print(R["source"], R["n"]) } }
            }
        }

        run(sources { file("first") { path = first }; file("second") { path = second } }, analyzers)

        assertEquals(2000, out.lines().size)
        for (analyzer in listOf("x", "y")) {
            for (source in listOf("first", "second")) {
                val prefix = "$analyzer\t$source\t"
                assertEquals((1..500).map { "$prefix$it.0" }, out.lines().filter { it.startsWith(prefix) })
            }
        }
    }

    @Test
    fun `SKIP reports invalid lines and continues`() {
        val log = logFile("""{"service":"a"}""" + "\n\noops\n" + """{"service":"a"}""" + "\n")

        run(sources { file("log") { path = log; invalid = SKIP } }, countServices)

        assertEquals(listOf("count\tservices\ta\t2"), out.lines())
        assertEquals(2, err.lines().size)
        assertContains(err.lines()[0], "строка 2")
        assertContains(err.lines()[1], "строка 3")
    }

    @Test
    fun `FAIL stops the program and END is not executed`() {
        val log = logFile("""{"service":"a"}""" + "\noops\n")

        val error = assertFailsWith<ProcessingException> {
            run(sources { file("log") { path = log; invalid = FAIL } }, countServices)
        }

        assertContains(error.message!!, "источник 'log', запись 2 (строка 2)")
        assertEquals(emptyList(), out.lines())
    }

    @Test
    fun `rule error tells where it happened and keeps the cause`() {
        val log = logFile("""{"service":"a"}""" + "\n" + """{"level":"ERROR"}""")

        val error = assertFailsWith<ProcessingException> {
            run(sources { file("log") { path = log } }, countServices)
        }

        for (detail in listOf("'count'", "'count-all'", "'log'", "запись 2", "service")) {
            assertContains(error.message!!, detail)
        }
        assertTrue(generateSequence<Throwable>(error) { it.cause }.any { it is FieldAccessException })
    }

    @Test
    fun `missing file is an error`() {
        val error = assertFailsWith<ProcessingException> {
            run(sources { file("log") { path = "no-such-file.log" } }, countServices)
        }
        assertContains(error.message!!, "'log'")
    }

    @Test
    fun `FOLLOW waits for the end of the line`() = runBlocking {
        val log = File(logFile("""{"n":1}""" + "\n" + """{"n":"""))
        val analyzers = analyzers { analyzer("a") { on("all") action { print(R["n"]) } } }
        val pipeline = Pipeline(sources { file("log") { path = log.path; mode = FOLLOW } }, analyzers)
        val job = launch(Dispatchers.Default) { runPipeline(pipeline, PrintStream(out), PrintStream(err)) }

        waitForLines(1)
        delay(500)
        assertEquals(listOf("a\t1.0"), out.lines())

        log.appendText("2}\n")
        waitForLines(2)
        assertEquals(listOf("a\t1.0", "a\t2.0"), out.lines())
        job.cancelAndJoin()
    }

    private val countServices = analyzers {
        analyzer("count") {
            on("count-all") action { countBy("services", R.string("service")) }
            END { report("services") }
        }
    }

    private var files = 0

    private fun logFile(content: String): String =
        directory.resolve("log${files++}.ndjson").createFile().apply { writeText(content) }.absolutePathString()

    private fun run(sources: List<SourceConfig>, analyzers: List<AnalyzerConfig>) = runBlocking {
        withTimeout(20.seconds) { runPipeline(Pipeline(sources, analyzers), PrintStream(out), PrintStream(err)) }
    }

    private suspend fun waitForLines(count: Int) = withTimeout(10.seconds) {
        while (out.lines().size < count) delay(20)
    }

    private fun ByteArrayOutputStream.lines(): List<String> = toString().lines().dropLast(1)
}
