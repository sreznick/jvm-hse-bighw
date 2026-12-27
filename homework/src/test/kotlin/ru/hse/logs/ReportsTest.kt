package ru.hse.logs

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Path
import kotlin.io.path.pathString
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.io.TempDir

class ReportsTest {
    @TempDir
    lateinit var directory: Path

    private val out = ByteArrayOutputStream()

    private val counting = analyzers {
        analyzer("a") {
            val total = variable("total", 0L)
            on("odd") { R.number("n") % 2 == 1.0 } action {
                total.value += 1
                countBy("odd", "n${R.number("n").toInt()}")
            }
        }
    }

    @Test
    fun `afterEach captures exactly every Nth record`() {
        run(
            5, counting,
            reports {
                report("r") { analyzers("a"); variables("total"); counters("odd", "unused"); afterEach(2); stdout() }
            },
        )

        assertEquals(
            listOf(
                "r\ta\trecords\t2", "r\ta\tvariable\ttotal\t1",
                "r\ta\tcounter\todd\tn1\t1", "r\ta\tcounter\tunused\t(пусто)",
                "r\ta\trecords\t4", "r\ta\tvariable\ttotal\t2",
                "r\ta\tcounter\todd\tn1\t1", "r\ta\tcounter\todd\tn3\t1", "r\ta\tcounter\tunused\t(пусто)",
            ),
            out.toString().lines().dropLast(1),
        )
    }

    @Test
    fun `report without selections contains only the number of records`() {
        run(1, counting, reports { report("r") { analyzers(ALL); afterEach(1); stdout() } })
        assertEquals("r\ta\trecords\t1\n", out.toString())
    }

    @Test
    fun `reports share a file that is cleared once`() {
        val file = directory.resolve("nested/report.txt")
        val config = reports {
            report("first") { analyzers(ALL); afterEach(1); file(file.pathString) }
            report("second") { analyzers(ALL); afterEach(2); file("${file.parent}/./report.txt") }
        }

        repeat(2) { run(2, counting, config) }

        assertEquals(
            listOf("first\ta\trecords\t1", "first\ta\trecords\t2", "second\ta\trecords\t2"),
            file.readLines(),
        )
    }

    @Test
    fun `periodic reports work without new records`() = runBlocking {
        val pipeline = Pipeline(
            sources { file("log") { path = log(3); mode = FOLLOW } },
            counting,
            reports { report("r") { analyzers(ALL); variables(ALL); every(100.milliseconds); stdout() } },
        )
        val job = launch(Dispatchers.Default) { runPipeline(pipeline, PrintStream(out)) }

        withTimeout(10.seconds) {
            while (Regex("records\t3").findAll(out.toString()).count() < 3) delay(20)
        }
        job.cancelAndJoin()
    }

    @Test
    fun `periodic report does not delay the end of the program`() {
        run(3, counting, reports { report("r") { analyzers(ALL); every(10.minutes); stdout() } })
        assertEquals("", out.toString())
    }

    @Test
    fun `slow destination loses nothing and keeps snapshots together`() {
        val slow = object : OutputStream() {
            override fun write(b: Int) = out.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) {
                Thread.sleep(1)
                out.write(b, off, len)
            }
        }
        val analyzers = analyzers {
            for (name in listOf("x", "y")) analyzer(name) { on("all") action { print(R["n"]) } }
        }
        val reports = reports { report("r") { analyzers(ALL); counters("c"); afterEach(1); stdout() } }

        run(300, analyzers, reports, PrintStream(slow))

        val lines = out.toString().lines().dropLast(1)
        assertEquals(2 * 300 * 3, lines.size)
        for ((index, line) in lines.withIndex()) {
            val (report, analyzer, kind) = line.split("\t") + ""
            if (report == "r" && kind == "records") {
                assertTrue(lines[index + 1].startsWith("r\t$analyzer\tcounter\t"), lines[index + 1])
            }
        }
    }

    private fun log(records: Int): String = directory.resolve("log.ndjson").apply {
        writeText((1..records).joinToString("") { """{"n":$it}""" + "\n" })
    }.pathString

    private fun run(
        records: Int,
        analyzers: List<AnalyzerConfig>,
        reports: List<ReportConfig>,
        stdout: PrintStream = PrintStream(out),
    ) = runBlocking {
        val sources = sources { file("log") { path = log(records) } }
        withTimeout(30.seconds) { runPipeline(Pipeline(sources, analyzers, reports), stdout) }
    }
}
