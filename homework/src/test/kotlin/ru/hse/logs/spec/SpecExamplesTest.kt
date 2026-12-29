package ru.hse.logs.spec

import org.junit.jupiter.api.io.TempDir
import ru.hse.logs.dsl.analyzers
import ru.hse.logs.dsl.reports
import ru.hse.logs.dsl.sources
import ru.hse.logs.engine.validate
import ru.hse.logs.execute
import ru.hse.logs.file
import ru.hse.logs.once
import ru.hse.logs.test
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** Примеры из постановки без изменений: они обязаны компилироваться и проходить валидацию. */
class SpecExamplesTest {
    @TempDir lateinit var dir: Path

    private val inputs = sources {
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

    private val processing = analyzers {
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

    private val reporting = reports {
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
        report("slow_total") {
            analyzers("slow_requests")
            variables("total")
            every(30.seconds)
            file("reports/slow.txt")
        }
    }

    private val moreReporting = reports {
        report("full_state") {
            analyzers(ALL)
            variables(ALL)
            counters(ALL)
            every(60.seconds)
            file("reports/full.txt")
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
        report("slow_progress") {
            analyzers("slow_requests")
            variables("total")
            afterEach(100)
            file("reports/slow-progress.txt")
        }
    }

    @Test fun `examples are valid`() {
        validate(inputs, processing, reporting)
        validate(inputs, processing, moreReporting)
    }

    @Test fun `errors and slow requests`() = test {
        val input = dir.file(
            "in",
            """
            {"timestamp":"t1","level":"ERROR","service":"orders","message":"m1","duration":1500}
            {"timestamp":"t2","level":"ERROR","service":"billing","message":null,"duration":1000}
            {"timestamp":"t3","level":"ERROR","service":"billing","message":"m3"}
            """.trimIndent(),
        )
        val lines = execute(once(input), processing).lines
        assertEquals(
            listOf("errors\tservices\tbilling\t2", "errors\tservices\torders\t1"),
            lines.filter { it.startsWith("errors") },
        )
        assertEquals(
            listOf(
                "slow_requests\tStarting slow request analysis",
                "slow_requests\tt1\torders\tm1",
                "slow_requests\tt2\tbilling\tnull",
                "slow_requests\tSlow requests:\t2",
            ),
            lines.filter { it.startsWith("slow") },
        )
    }

    @Test fun `lifecycle example, empty input and repeated run`() = test {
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
        }
        for ((input, total) in listOf("{}\n{}" to 12, "{}\n{}\n" to 12, "" to 10)) {
            assertEquals(
                listOf(
                    "lifecycle\tStarting", "lifecycle\tInitial total:\t10",
                    "lifecycle\tFinal total:\t$total", "lifecycle\tFinished",
                ),
                execute(once(dir.file("in", input)), lifecycle).lines,
            )
        }
    }
}
