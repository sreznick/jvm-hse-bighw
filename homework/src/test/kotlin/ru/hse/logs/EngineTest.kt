package ru.hse.logs

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.io.TempDir
import ru.hse.logs.dsl.StateContext
import ru.hse.logs.dsl.analyzers
import ru.hse.logs.dsl.reports
import ru.hse.logs.dsl.sources
import ru.hse.logs.engine.processLogs
import ru.hse.logs.model.AnalyzerException
import ru.hse.logs.model.OutputException
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class EngineTest {
    @TempDir lateinit var dir: Path

    // --- Анализаторы ---

    @Test fun `all matching rules run in order and see state changes`() = test {
        val processing = analyzers {
            analyzer("a") {
                val seen = variable("seen", false)
                val text = variable("text", "")
                on("first") { !seen.value } action { seen.value = true; text.value += "1" }
                on("second") { seen.value } action { text.value += "2" }
                on("never") { false } action { text.value += "!" }
                on("all") action { print(text.value) }
            }
        }
        assertEquals(listOf("a\t12", "a\t122"), execute(once(dir.file("in", ids(1..2))), processing).lines)
    }

    @Test fun `every analyzer gets every record in source order`() = test {
        val processing = analyzers {
            repeat(3) { index -> analyzer("a$index") { on("all") action { print(R.source, R.number("id").toInt()) } } }
        }
        val inputs = sources {
            for (name in listOf("x", "y")) file(name) {
                path = dir.file(name, ids(1..500))
                mode = ONCE
                invalid = FAIL
            }
        }
        val lines = execute(inputs, processing).lines
        assertEquals(3 * 2 * 500, lines.size)
        for (analyzer in 0..2) for (source in listOf("x", "y")) {
            assertEquals((1..500).map { "a$analyzer\t$source\t$it" }, lines.filter { it.startsWith("a$analyzer\t$source\t") })
        }
    }

    @Test fun `analyzers run concurrently`() = test {
        val meeting = CyclicBarrier(2)
        val processing = analyzers {
            repeat(2) { analyzer("a$it") { on("all") action { meeting.await(5, TimeUnit.SECONDS) } } }
        }
        execute(once(dir.file("in", ids(1..3))), processing)
    }

    @Test fun `counters and variables have separate namespaces, line breaks are escaped`() = test {
        val processing = analyzers {
            analyzer("a") {
                val same = variable("same", 1.5)
                END {
                    countBy("same", "b\nc")
                    countBy("same", "a")
                    report("same")
                    report("unused")
                    print(same.value, null, true)
                    print()
                }
            }
        }
        assertEquals(
            listOf("a\tsame\ta\t1", "a\tsame\tb\\nc\t1", "a\t1.5\tnull\ttrue", "a"),
            execute(sources { }, processing).lines,
        )
    }

    // --- Ошибки ---

    @Test fun `errors in blocks name the analyzer, stage and record`() = test {
        val original = IllegalStateException("boom")
        fun fail(): Nothing = throw original
        val input = once(dir.file("in", ids(1..3)))

        suspend fun failure(captured: Captured = Captured(), block: ru.hse.logs.dsl.AnalyzerBuilder.() -> Unit) =
            assertFailsWith<AnalyzerException> {
                execute(input, analyzers { analyzer("a", block) }, captured = captured)
            }.also { assertSame(original, it.cause); assertEquals("a", it.analyzer) }

        assertContains(failure { BEGIN { fail() } }.message!!, "BEGIN")
        assertContains(failure { END { fail() } }.message!!, "END")
        assertContains(failure { on("rule") { fail() } action { } }.message!!, "'rule'")

        val captured = Captured()
        val error = failure(captured) {
            on("rule") action { print(R["id"]); if (R.number == 2L) fail() }
            END { print("end") }
        }
        assertContains(error.message!!, "'rule' (источник 'app', запись 2, строка 2)")
        assertEquals(listOf("a\t1.0", "a\t2.0"), captured.lines) // результаты до ошибки выданы, END не выполнен
    }

    @Test fun `CancellationException from a rule is an ordinary error`() = test {
        val processing = analyzers { analyzer("a") { on("r") action { throw CancellationException("mine") } } }
        assertFailsWith<AnalyzerException> { execute(once(dir.file("in", ids(1..1))), processing) }
    }

    @Test fun `END of any analyzer does not run if another one fails on a record`() = test {
        val processing = analyzers {
            analyzer("quick") { END { print("end") } }
            analyzer("failing") { on("r") action { Thread.sleep(200); error("boom") } }
        }
        val captured = Captured()
        assertFailsWith<AnalyzerException> { execute(once(dir.file("in", ids(1..1))), processing, captured = captured) }
        assertEquals(emptyList(), captured.lines)
    }

    @Test fun `variable of another analyzer is rejected`() = test {
        val processing = analyzers {
            lateinit var foreign: ru.hse.logs.dsl.Variable<Int>
            analyzer("a") { foreign = variable("v", 1) }
            analyzer("b") { BEGIN { print(foreign.value) } }
        }
        assertContains(assertFailsWith<AnalyzerException> { execute(sources { }, processing) }.message!!, "'v'")
    }

    @Test fun `output failure stops the program even while sources wait`() = test {
        val broken = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
        }
        val processing = analyzers { analyzer("a") { on("all") action { print("x") } } }
        val error = assertFailsWith<OutputException> {
            processLogs(follow(dir.file("in", ids(1..1000))), processing, stdout = broken, stderr = Captured().err)
        }
        assertEquals("disk full", error.cause?.message)
        val report = reports { report("r") { analyzers(ALL); afterEach(1); file(dir.toString()) } }
        assertFailsWith<OutputException> { execute(sources { }, processing, report) }
    }

    @Test fun `cancellation interrupts a sleeping rule and skips END`() = test {
        val started = CountDownLatch(1)
        val processing = analyzers {
            analyzer("a") {
                on("all") action { started.countDown(); Thread.sleep(60_000) }
                END { print("end") }
            }
        }
        val captured = Captured()
        coroutineScope {
            val job = launch { execute(once(dir.file("in", ids(1..1))), processing, captured = captured) }
            eventually { started.count == 0L }
            job.cancelAndJoin()
        }
        assertEquals(emptyList(), captured.lines)
    }

    // --- Ограниченная память ---

    /** Поток, который ничего не принимает до вызова [open]. */
    private class Gate : OutputStream() {
        private val latch = CountDownLatch(1)
        val received = Captured()
        fun open() = latch.countDown()
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            latch.await()
            received.out.write(b, off, len)
        }
    }

    @Test fun `slow output suspends processing without losing results`() = test {
        val total = 20_000
        val processed = AtomicInteger()
        val processing = analyzers {
            analyzer("a") { on("all") action { processed.incrementAndGet(); print("x".repeat(100)) } }
        }
        val gate = Gate()
        coroutineScope {
            launch { processLogs(once(dir.file("in", ids(1..total))), processing, stdout = gate, stderr = Captured().err) }
            delay(500.milliseconds)
            assertTrue(processed.get() in 1..500, "обработано ${processed.get()}")
            gate.open()
        }
        assertEquals(total, gate.received.lines.size)
    }

    @Test fun `slow analyzer bounds the lead of the others`() = test {
        val release = CountDownLatch(1)
        val fast = AtomicInteger()
        val processing = analyzers {
            analyzer("fast") { on("all") action { fast.incrementAndGet() } }
            analyzer("slow") { on("all") action { release.await() } }
        }
        coroutineScope {
            launch { execute(once(dir.file("in", ids(1..5_000))), processing) }
            delay(300.milliseconds)
            assertTrue(fast.get() in 1..200, "обработано ${fast.get()}")
            release.countDown()
        }
        assertEquals(5_000, fast.get())
    }

    // --- Отчёты ---

    private fun StateContext.countEven(id: Double) {
        if (id % 2 == 0.0) countBy("even", "yes")
    }

    private val counting = analyzers {
        analyzer("a") {
            val total = variable("total", 0L)
            on("before") action { total.value += 1; countEven(R.number("id")) }
        }
    }

    @Test fun `afterEach reports every boundary and clears the file once`() = test {
        val file = dir.resolve("sub/out.txt")
        val reports = reports {
            report("r2") { analyzers("a"); variables("total"); counters("even", "none"); afterEach(2); file(file.toString()) }
            report("r3") { analyzers(ALL); afterEach(3); file("$dir/sub/../sub/out.txt") }
        }
        val input = once(dir.file("in", ids(1..5)))
        repeat(2) { execute(input, counting, reports) }
        fun r2(n: Int) = listOf(
            "r2\ta\tprocessed\t$n", "r2\ta\tvariable\ttotal\t$n",
            "r2\ta\tcounter\teven\tyes\t${n / 2}", "r2\ta\tcounter\tnone\t(empty)",
        )
        assertEquals(r2(2) + "r3\ta\tprocessed\t3" + r2(4), file.readLines())
    }

    @Test fun `skipped records are not counted`() = test {
        val file = dir.file("in", "{\"id\":1}\nbad\n{\"id\":2}\n")
        val input = sources { file("app") { path = file; mode = ONCE; invalid = SKIP } }
        val reports = reports { report("r") { analyzers(ALL); afterEach(1); stdout() } }
        assertEquals(listOf("r\ta\tprocessed\t1", "r\ta\tprocessed\t2"), execute(input, counting, reports).lines)
    }

    @Test fun `periodic reports work without new records`() = test {
        val out = dir.resolve("out")
        val reports = reports { report("r") { analyzers(ALL); counters(ALL); every(50.milliseconds); file(out.toString()) } }
        coroutineScope {
            val job = launch { execute(follow(dir.file("in", ids(1..2))), counting, reports) }
            eventually { out.toFile().exists() && out.readText().split("r\ta\tprocessed\t2").size > 4 }
            job.cancelAndJoin()
        }
    }

    @Test fun `infrequent periodic report does not delay the end`() = test {
        val reports = reports { report("r") { analyzers(ALL); every(1_000_000.milliseconds); stdout() } }
        assertEquals(emptyList(), execute(once(dir.file("in", ids(1..2))), counting, reports).lines)
    }

    @Test fun `snapshots are consistent and not mixed with other lines`() = test {
        val processing = analyzers {
            repeat(3) { index ->
                analyzer("a$index") {
                    val x = variable("x", 0)
                    val y = variable("y", 0)
                    on("x") action { x.value += 1; print("result") }
                    on("y") action { y.value += 1 }
                }
            }
        }
        val reports = reports {
            report("often") { analyzers(ALL); variables(ALL); every(1.milliseconds); stdout() }
            report("each") { analyzers(ALL); variables(ALL); afterEach(7); stdout() }
        }
        val lines = execute(once(dir.file("in", ids(1..3_000))), processing, reports).lines
        val headers = lines.indices.filter { "\tprocessed\t" in lines[it] }
        assertEquals(3 * (3_000 / 7), headers.count { lines[it].startsWith("each") })
        for (i in headers) {
            val (report, analyzer, _, count) = lines[i].split('\t')
            assertEquals("$report\t$analyzer\tvariable\tx\t$count", lines[i + 1])
            assertEquals("$report\t$analyzer\tvariable\ty\t$count", lines[i + 2])
        }
        assertEquals(9_000, lines.count { it.endsWith("\tresult") })
        assertEquals(9_000 + headers.size * 3, lines.size)
    }

    @Test fun `ticks are not accumulated while the destination is blocked`() = test {
        val gate = Gate()
        val reports = reports { report("r") { analyzers(ALL); every(5.milliseconds); stdout() } }
        coroutineScope {
            val job = launch {
                processLogs(follow(dir.file("in", ids(1..1))), counting, reports, gate, Captured().err)
            }
            delay(1_000.milliseconds) // около 200 срабатываний
            gate.open()
            eventually { gate.received.lines.isNotEmpty() }
            val burst = gate.received.lines.size
            job.cancelAndJoin()
            assertTrue(burst < 60, "накоплено $burst")
        }
    }
}
