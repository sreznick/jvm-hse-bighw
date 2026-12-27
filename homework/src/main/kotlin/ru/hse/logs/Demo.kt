package ru.hse.logs

import kotlin.time.Duration.Companion.seconds

data class DemoOptions(
    val file: String = "homework/examples/application.ndjson",
    val url: String = "http://127.0.0.1:8080/logs",
    val reportsDirectory: String = "build/log-reports",
)

class Demo(val description: String, val create: (DemoOptions) -> Pipeline)

val demos: Map<String, Demo> = linkedMapOf(
    "file" to Demo("прочитать файл один раз", ::fileDemo),
    "http" to Demo("загрузить логи с HTTP-сервера", ::httpDemo),
    "follow" to Demo("следить за файлом, раз в 5 секунд печатать отчёт (остановка: Ctrl+C)", ::followDemo),
    "all" to Demo("файл и HTTP одновременно, отчёты в файлы", ::allDemo),
)

private fun fileDemo(options: DemoOptions) = Pipeline(
    sources = sources {
        file("application") {
            path = options.file
            mode = ONCE
            invalid = SKIP
        }
    },
    analyzers = errorsAndSlowRequests(),
)

private fun httpDemo(options: DemoOptions) = Pipeline(
    sources = sources {
        http("server") {
            url = options.url
            poll = 1.seconds
            timeout = 5.seconds
            retry {
                attempts = 3
                delay = 1.seconds
            }
            invalid = SKIP
        }
    },
    analyzers = errorsAndSlowRequests(),
)

private fun followDemo(options: DemoOptions) = Pipeline(
    sources = sources {
        file("application") {
            path = options.file
            mode = FOLLOW
            invalid = SKIP
        }
    },
    analyzers = errorsAndSlowRequests(),
    reports = reports {
        report("full_state") {
            analyzers(ALL)
            variables(ALL)
            counters(ALL)
            every(5.seconds)
            stdout()
        }
    },
)

private fun allDemo(options: DemoOptions) = Pipeline(
    sources = fileDemo(options).sources + httpDemo(options).sources,
    analyzers = errorsAndSlowRequests(),
    reports = reports {
        report("statistics") {
            analyzers(ALL)
            every(1.seconds)
            stderr()
        }
        report("errors_by_service") {
            analyzers("errors")
            counters("services")
            afterEach(3)
            file("${options.reportsDirectory}/services.txt")
        }
        report("slow_total") {
            analyzers("slow_requests")
            variables("total")
            afterEach(1)
            file("${options.reportsDirectory}/slow.txt")
        }
    },
)

private fun errorsAndSlowRequests() = analyzers {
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

        on("slow") { (R.numberOrNull("duration") ?: 0.0) >= 1000.0 } action {
            total.value += 1
            print(R["timestamp"], R["service"], R["message"])
        }
        END {
            print("Slow requests:", total.value)
        }
    }
}
