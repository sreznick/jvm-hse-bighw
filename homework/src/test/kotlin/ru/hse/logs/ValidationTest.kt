package ru.hse.logs

import org.junit.jupiter.api.io.TempDir
import ru.hse.logs.dsl.*
import ru.hse.logs.model.ConfigurationException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ValidationTest {
    @TempDir lateinit var dir: Path

    private val analyzers = analyzers {
        analyzer("a") { variable("x", 1) }
        analyzer("b") { variable("y", "text") }
    }

    private suspend fun problems(
        sources: SourcesDescription = sources { },
        analyzers: AnalyzersDescription = this.analyzers,
        reports: ReportsDescription = reports { },
    ): List<String> = assertFailsWith<ConfigurationException> { execute(sources, analyzers, reports) }.problems

    /** Ожидаем ровно одну проблему, в которой упомянуты все [parts]. */
    private suspend fun reportProblem(vararg parts: String, block: ReportBuilder.() -> Unit) {
        val problem = problems(reports = reports { report("r", block) }).single()
        assertContains(problem, "'r'")
        parts.forEach { assertContains(problem, it) }
    }

    @Test fun `missing parameters name the source`() = test {
        val problems = problems(sources { file("f") { }; http("h") { retry { } } })
        for (parameter in listOf("path", "mode", "invalid")) {
            assertTrue(problems.any { "'f'" in it && parameter in it }, parameter)
        }
        for (parameter in listOf("url", "poll", "timeout", "attempts", "delay", "maxResponseBytes", "invalid")) {
            assertTrue(problems.any { "'h'" in it && parameter in it }, parameter)
        }
    }

    @Test fun `incorrect HTTP values`() = test {
        fun source(address: String, interval: Duration, repeats: Int, limit: Int) = sources {
            http("h") {
                url = address
                poll = interval
                timeout = interval
                retry { attempts = repeats; delay = interval }
                maxResponseBytes = limit
                invalid = FAIL
            }
        }
        assertEquals(6, problems(source("ftp://host/", Duration.ZERO, -1, 0)).size)
        for (address in listOf("", "localhost:8080", "http://", "http://bad host/", "http://h:99999/")) {
            assertContains(problems(source(address, 1.seconds, 0, 1)).single(), "url")
        }
    }

    @Test fun `duplicate names`() = test {
        val input = sources {
            repeat(2) { file("same") { path = "f"; mode = ONCE; invalid = FAIL } }
        }
        assertContains(problems(input).single(), "'same'")

        val duplicated = analyzers {
            repeat(2) { analyzer("a") { } }
            analyzer("c") {
                variable("v", 1); variable("v", 2)
                on("rule") action { }
                on("rule") action { }
                on("incomplete") { true }
            }
        }
        assertEquals(4, problems(analyzers = duplicated).size)

        val report: ReportBuilder.() -> Unit = { analyzers(ALL); every(1.seconds); stdout() }
        assertContains(problems(reports = reports { report("r", report); report("r", report) }).single(), "'r'")
    }

    @Test fun `report settings`() = test {
        reportProblem("analyzers") { every(1.seconds); stdout() }
        reportProblem("analyzers") { analyzers(); every(1.seconds); stdout() }
        reportProblem("несколько") { analyzers(ALL); analyzers("a"); every(1.seconds); stdout() }
        reportProblem("nobody") { analyzers("nobody"); every(1.seconds); stdout() }
        reportProblem("every") { analyzers(ALL); stdout() }
        reportProblem("несколько") { analyzers(ALL); every(1.seconds); afterEach(1); stdout() }
        reportProblem("every") { analyzers(ALL); every(Duration.ZERO); stdout() }
        reportProblem("afterEach") { analyzers(ALL); afterEach(0); stdout() }
        reportProblem("получатель") { analyzers(ALL); afterEach(1) }
        reportProblem("несколько") { analyzers(ALL); afterEach(1); stdout(); stderr() }
        reportProblem("'b'", "'x'") { analyzers(ALL); variables("x"); afterEach(1); stdout() }
        reportProblem("variables") { analyzers(ALL); variables(ALL); variables(ALL); afterEach(1); stdout() }
        reportProblem("counters") { analyzers(ALL); counters(ALL); counters("c"); afterEach(1); stdout() }
    }

    @Test fun `report must not overwrite an input file and nothing is opened`() = test {
        val input = dir.file("in", "{}\n")
        val other = dir.resolve("other")
        val hardLink = Files.createLink(dir.resolve("link"), Path.of(input))
        for (path in listOf(input, "$dir/sub/../in", hardLink.toString())) {
            val reports = reports {
                report("other") { analyzers(ALL); afterEach(1); file(other.toString()) }
                report("r") { analyzers(ALL); afterEach(1); file(path) }
            }
            assertContains(problems(once(input), reports = reports).single(), "'r'")
        }
        assertEquals("{}\n", Path.of(input).readText())
        assertFalse(Files.exists(other))
    }
}
