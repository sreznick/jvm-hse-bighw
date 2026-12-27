package ru.hse.logs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class DslTest {
    @Test
    fun `sources example from the task`() {
        val inputs = sources {
            file("application") {
                path = "logs/app.log"
                mode = FOLLOW
                invalid = SKIP
            }
            file("archive") {
                path = "logs/archive.log"
                mode = ONCE
                invalid = FAIL
            }
            http("billing") {
                url = "http://localhost:8080/logs"
                poll = 2.seconds
                timeout = 5.seconds
                retry {
                    attempts = 3
                    delay = 1.seconds
                }
                maxResponseBytes = 1048576
                invalid = FAIL
            }
        }

        assertEquals(
            listOf(
                FileSourceConfig("application", "logs/app.log", FileMode.FOLLOW, InvalidPolicy.SKIP),
                FileSourceConfig("archive", "logs/archive.log", FileMode.ONCE, InvalidPolicy.FAIL),
                HttpSourceConfig(
                    "billing", "http://localhost:8080/logs", 2.seconds, 5.seconds, 3, 1.seconds, 1048576,
                    InvalidPolicy.FAIL,
                ),
            ),
            inputs,
        )
    }

    @Test
    fun `analyzers example from the task`() {
        val processing = analyzers {
            analyzer("errors") {
                on("count-errors") { R.stringOrNull("level") == "ERROR" } action {
                    countBy("services", R.string("service"))
                }
                END {
                    report("services")
                }
            }
            analyzer("slow_requests") {
                val total = variable("total", 0L)

                BEGIN {
                    print("Starting slow request analysis")
                }

                on("slow") {
                    (R.numberOrNull("duration") ?: 0.0) >= 1000.0
                } action {
                    total.value += 1
                    print(R["timestamp"], R["service"], R["message"])
                }
                END {
                    print("Slow requests:", total.value)
                }
            }
        }

        val billing = fields("level" to text("ERROR"), "service" to text("billing"), "duration" to number(1500.0))
        val orders = fields("level" to text("ERROR"), "service" to text("orders"))

        assertEquals(
            listOf("errors\tservices\tbilling\t2", "errors\tservices\torders\t1"),
            runDirectly(processing[0], billing, orders, billing),
        )
        assertEquals(
            listOf(
                "slow_requests\tStarting slow request analysis",
                "slow_requests\tnull\tbilling\tnull",
                "slow_requests\tSlow requests:\t1",
            ),
            runDirectly(processing[1], billing, orders),
        )
    }

    @Test
    fun `every run starts from the initial state`() {
        val lifecycle = analyzers {
            analyzer("lifecycle") {
                val total = variable("total", 0L)

                BEGIN {
                    total.value = 10L
                    print("Starting")
                }
                BEGIN {
                    print("Initial total:", total.value)
                }

                on("all") action {
                    total.value += 1
                }

                END {
                    print("Final total:", total.value)
                }
                END {
                    print("Finished")
                }
            }
        }.single()

        val expected = listOf(
            "lifecycle\tStarting", "lifecycle\tInitial total:\t10", "lifecycle\tFinal total:\t12", "lifecycle\tFinished",
        )
        assertEquals(expected, runDirectly(lifecycle, fields(), fields()))
        assertEquals(expected, runDirectly(lifecycle, fields(), fields()))
        assertEquals(0L, AnalyzerState(lifecycle).variableValues()["total"])
    }

    @Test
    fun `reports examples from the task`() {
        val reporting = reports {
            report("statistics") {
                analyzers(ALL)
                every(10.seconds)
                stderr()
            }
            report("errors_by_service") {
                analyzers("errors")
                counters("services")
                afterEach(1000)
                file("reports/services.txt")
            }
            report("progress") {
                analyzers("errors", "slow_requests")
                afterEach(500)
                stderr()
            }
            report("error_details") {
                analyzers("errors")
                counters(ALL)
                variables(ALL)
                every(15.seconds)
                stdout()
            }
        }

        assertEquals(4, reporting.size)
        assertEquals(Selection.All, reporting[0].analyzers)
        assertNull(reporting[0].variables)
        assertEquals(
            ReportConfig(
                "errors_by_service", Selection.Names(listOf("errors")), null, Selection.Names(listOf("services")),
                Trigger.AfterEach(1000), Destination.File("reports/services.txt"),
            ),
            reporting[1],
        )
    }

    @Test
    fun `incomplete or repeated settings are rejected`() {
        assertFailsWith<ConfigException> { sources { file("a") { } } }
        assertFailsWith<ConfigException> { sources { http("a") { } } }
        assertFailsWith<ConfigException> { analyzers { analyzer("a") { on("no-action") } } }
        assertFailsWith<ConfigException> { reports { report("a") { analyzers(ALL); stdout() } } }
        assertFailsWith<ConfigException> {
            reports { report("a") { analyzers(ALL); every(1.seconds); afterEach(5); stdout() } }
        }
    }

    private fun runDirectly(config: AnalyzerConfig, vararg records: Fields): List<String> {
        val output = mutableListOf<String>()
        val state = AnalyzerState(config)
        val lifecycle = LifecycleScope(state, output::add)
        config.begin.forEach { lifecycle.it() }
        for (record in records) {
            for (rule in config.rules) {
                if (rule.condition(ConditionScope(state, record))) rule.action(ActionScope(state, record, output::add))
            }
        }
        config.end.forEach { lifecycle.it() }
        return output
    }
}
