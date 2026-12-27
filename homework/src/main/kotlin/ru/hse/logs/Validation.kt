package ru.hse.logs

import java.io.File
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Files
import kotlin.time.Duration

fun validate(pipeline: Pipeline) {
    val errors = buildList {
        checkSources(pipeline.sources)
        checkAnalyzers(pipeline.analyzers)
        checkReports(pipeline)
    }
    if (errors.isNotEmpty()) throw ConfigException(errors.joinToString("\n"))
}

private fun MutableList<String>.checkSources(sources: List<SourceConfig>) {
    checkUnique("Источник", sources.map { it.name })
    for (source in sources) {
        fun check(valid: Boolean, problem: String) {
            if (!valid) add("Источник '${source.name}': $problem")
        }
        when (source) {
            is FileSourceConfig -> check(source.path.isNotBlank(), "path не должен быть пустым")
            is HttpSourceConfig -> {
                check(isHttpUrl(source.url), "url = '${source.url}' не является корректным адресом http(s)")
                check(source.poll.isValidInterval(), "poll = ${source.poll} должен быть положительным")
                check(source.timeout.isValidInterval(), "timeout = ${source.timeout} должен быть положительным")
                check(source.retryDelay.isValidInterval(), "delay = ${source.retryDelay} должен быть положительным")
                check(source.retryAttempts >= 0, "attempts = ${source.retryAttempts} не может быть отрицательным")
                check(
                    source.maxResponseBytes > 0,
                    "maxResponseBytes = ${source.maxResponseBytes} должен быть положительным",
                )
            }
        }
    }
}

private fun MutableList<String>.checkAnalyzers(analyzers: List<AnalyzerConfig>) {
    checkUnique("Анализатор", analyzers.map { it.name })
    for (analyzer in analyzers) {
        checkUnique("Анализатор '${analyzer.name}': правило", analyzer.rules.map { it.name })
        checkUnique("Анализатор '${analyzer.name}': переменная", analyzer.variables.map { it.name })
    }
}

private fun MutableList<String>.checkReports(pipeline: Pipeline) {
    checkUnique("Отчёт", pipeline.reports.map { it.name })
    val analyzers = pipeline.analyzers.associateBy { it.name }

    for (report in pipeline.reports) {
        fun problem(text: String) = add("Отчёт '${report.name}': $text")

        if (report.analyzers is Selection.Names) {
            for (name in report.analyzers.names - analyzers.keys) problem("неизвестный анализатор '$name'")
        }
        if (report.variables is Selection.Names) {
            for (analyzer in pipeline.analyzers.filter { report.includes(it.name) }) {
                for (name in report.variables.names - analyzer.variables.map { it.name }.toSet()) {
                    problem("в анализаторе '${analyzer.name}' нет переменной '$name'")
                }
            }
        }
        for ((kind, selection) in listOf(
            "анализатор" to report.analyzers, "переменная" to report.variables, "счётчик" to report.counters,
        )) {
            if (selection is Selection.Names) checkUnique("Отчёт '${report.name}': $kind", selection.names)
        }

        when (val trigger = report.trigger) {
            is Trigger.Every ->
                if (!trigger.interval.isValidInterval()) problem("every(${trigger.interval}): нужен положительный интервал")
            is Trigger.AfterEach ->
                if (trigger.records <= 0) problem("afterEach(${trigger.records}): нужно положительное число записей")
        }

        val destination = report.destination
        if (destination is Destination.File) {
            if (destination.path.isBlank()) {
                problem("путь в file(...) не должен быть пустым")
            } else {
                pipeline.sources.filterIsInstance<FileSourceConfig>()
                    .filter { isSameFile(it.path, destination.path) }
                    .forEach { problem("файл ${destination.path} уже читает источник '${it.name}'") }
            }
        }
    }
}

private fun MutableList<String>.checkUnique(what: String, names: List<String>) {
    names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach { add("$what '$it': имя повторяется") }
}

private fun Duration.isValidInterval(): Boolean = isPositive() && isFinite()

private fun isHttpUrl(url: String): Boolean = try {
    val uri = URI(url)
    uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrEmpty() && uri.fragment == null
} catch (_: URISyntaxException) {
    false
}

private fun isSameFile(first: String, second: String): Boolean {
    val a = File(first)
    val b = File(second)
    return a.canonicalFile == b.canonicalFile || a.exists() && b.exists() && Files.isSameFile(a.toPath(), b.toPath())
}
