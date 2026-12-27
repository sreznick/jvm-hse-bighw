package ru.hse.logs

import java.nio.file.Path
import kotlin.io.path.pathString
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir

class ValidationTest {
    private val analyzer = analyzers { analyzer("a") { variable("total", 0L) } }

    @Test
    fun `source problems name the source and the parameter`() {
        val message = errors(
            sources = sources {
                file("same") { path = "a.log" }
                http("same") {
                    url = "localhost/logs"
                    poll = Duration.ZERO
                    timeout = (-1).seconds
                    retry { attempts = -1; delay = Duration.INFINITE }
                    maxResponseBytes = 0
                }
            },
        )
        val expected = listOf("повторяется", "url", "poll", "timeout", "attempts", "delay", "maxResponseBytes")
        assertEquals(expected.size, message.lines().size)
        for (detail in expected) assertContains(message, detail)
        for (line in message.lines()) assertContains(line, "'same'")
    }

    @Test
    fun `names inside analyzers are unique`() {
        val message = errors(
            analyzers = analyzers {
                analyzer("a") {
                    variable("v", 1)
                    variable("v", "text")
                    on("r") action { }
                    on("r") action { }
                }
                analyzer("a") { }
            },
        )
        assertEquals(3, message.lines().size)
    }

    @Test
    fun `reports refer to existing analyzers and variables`() {
        val message = errors(
            reports = reports {
                report("r") { analyzers("missing"); every(Duration.ZERO); stdout() }
                report("r") { analyzers(ALL); variables("total", "unknown"); afterEach(0); stdout() }
            },
        )
        for (detail in listOf("повторяется", "'missing'", "'unknown'", "every", "afterEach")) {
            assertContains(message, detail)
        }
        assertEquals(5, message.lines().size)
    }

    @Test
    fun `report cannot overwrite an input file`(@TempDir directory: Path) {
        val log = directory.resolve("app.log").apply { writeText("{}") }
        val pipeline = Pipeline(
            sources { file("log") { path = log.pathString } },
            analyzer,
            reports { report("r") { analyzers(ALL); afterEach(1); file("${directory.pathString}/x/../app.log") } },
        )

        assertFailsWith<ConfigException> { runBlocking { runPipeline(pipeline) } }
        assertEquals("{}", log.readText())
    }

    @Test
    fun `demos are valid and unknown arguments are rejected`() {
        for (name in demos.keys) validate(createPipeline(arrayOf(name, "--url", "http://example.org/logs")))
        assertFailsWith<ConfigException> { createPipeline(arrayOf("unknown")) }
        assertFailsWith<ConfigException> { createPipeline(arrayOf("file", "--file")) }
        assertFailsWith<ConfigException> { createPipeline(arrayOf("file", "--unknown", "x")) }
    }

    private fun errors(
        sources: List<SourceConfig> = emptyList(),
        analyzers: List<AnalyzerConfig> = analyzer,
        reports: List<ReportConfig> = emptyList(),
    ): String = assertFailsWith<ConfigException> { validate(Pipeline(sources, analyzers, reports)) }.message!!
}
