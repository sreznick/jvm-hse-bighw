package ru.hse.logs.demo

import ru.hse.logs.dsl.AnalyzersDescription
import ru.hse.logs.dsl.ReportsDescription
import ru.hse.logs.dsl.SourcesDescription
import ru.hse.logs.dsl.analyzers
import ru.hse.logs.dsl.reports
import ru.hse.logs.dsl.sources
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Параметры окружения демонстраций. */
class DemoSettings(val logFile: String, val logUrl: String, val reportsDir: String)

class Demo(
    val name: String,
    val description: String,
    val sources: (DemoSettings) -> SourcesDescription,
    val analyzers: () -> AnalyzersDescription,
    val reports: (DemoSettings) -> ReportsDescription,
)

val demos: List<Demo> = listOf(
    Demo("file", "однократное чтение файла, без дополнительных отчётов", ::fileInput, ::errorAnalysis) { reports { } },
    Demo("http", "HTTP-источник, отчёт после каждых 2 записей", ::httpInput, ::errorAnalysis, ::progressReports),
    Demo("mixed", "файл и HTTP одновременно, отчёты в файлы", ::mixedInput, ::errorAnalysis, ::fileReports),
    Demo("follow", "слежение за файлом до Ctrl+C, статистика каждые 5 с", ::followInput, ::messageAnalysis, ::liveReports),
)

// --- Источники ---

private fun fileInput(settings: DemoSettings) = sources {
    file("application") {
        path = settings.logFile
        mode = ONCE
        invalid = FAIL
    }
}

private fun followInput(settings: DemoSettings) = sources {
    file("application") {
        path = settings.logFile
        mode = FOLLOW
        invalid = SKIP
    }
}

private fun httpInput(settings: DemoSettings) = sources {
    http("billing") {
        url = settings.logUrl
        poll = 200.milliseconds
        timeout = 5.seconds
        retry {
            attempts = 3
            delay = 500.milliseconds
        }
        maxResponseBytes = 1048576
        invalid = SKIP
    }
}

private fun mixedInput(settings: DemoSettings) = sources {
    file("application") {
        path = settings.logFile
        mode = ONCE
        invalid = SKIP
    }
    http("billing") {
        url = settings.logUrl
        poll = 200.milliseconds
        timeout = 5.seconds
        retry {
            attempts = 3
            delay = 500.milliseconds
        }
        maxResponseBytes = 1048576
        invalid = FAIL
    }
}

// --- Анализаторы ---

/** Ошибки по сервисам и медленные запросы. */
private fun errorAnalysis() = analyzers {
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
        val slowest = variable("slowest", 0.0)

        BEGIN {
            print("Starting slow request analysis")
        }
        on("slow") { (R.numberOrNull("duration") ?: 0.0) >= 1000.0 } action {
            total.value += 1
            slowest.value = maxOf(slowest.value, R.number("duration"))
            print(R["timestamp"], R["service"], R["message"])
        }
        END {
            print("Slow requests:", total.value, "slowest:", slowest.value)
        }
    }
}

/** Регулярное выражение, логическая переменная и правило без условия. */
private fun messageAnalysis() = analyzers {
    analyzer("messages") {
        val timeoutSeen = variable("timeout_seen", false)
        val timeout = Regex("time-?out", RegexOption.IGNORE_CASE)

        on("levels") action {
            countBy("levels", R.stringOrNull("level") ?: "UNKNOWN")
        }
        on("first-timeout") { !timeoutSeen.value && timeout in R.stringOrNull("message").orEmpty() } action {
            timeoutSeen.value = true
            print("First timeout:", R["service"], R["message"])
        }
        END {
            report("levels")
        }
    }
}

// --- Отчёты ---

private fun progressReports(settings: DemoSettings) = reports {
    report("progress") {
        analyzers(ALL)
        afterEach(2)
        stderr()
    }
}

private fun fileReports(settings: DemoSettings) = reports {
    report("statistics") {
        analyzers(ALL)
        every(1.seconds)
        stderr()
    }
    report("errors_by_service") {
        analyzers("errors")
        counters("services")
        afterEach(3)
        file("${settings.reportsDir}/services.txt")
    }
    report("slow_total") {
        analyzers("slow_requests")
        variables(ALL)
        afterEach(1)
        file("${settings.reportsDir}/slow.txt")
    }
}

private fun liveReports(settings: DemoSettings) = reports {
    report("statistics") {
        analyzers(ALL)
        variables(ALL)
        counters(ALL)
        every(5.seconds)
        stdout()
    }
}
