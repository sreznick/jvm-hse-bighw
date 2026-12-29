package ru.hse.logs.engine

import ru.hse.logs.dsl.*
import ru.hse.logs.model.ConfigurationException
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.time.Duration

/**
 * Проверяет описания до открытия источников и файлов и собирает сразу все найденные проблемы.
 * @throws ConfigurationException если найдена хотя бы одна проблема
 */
internal fun validate(
    sources: SourcesDescription,
    analyzers: AnalyzersDescription,
    reports: ReportsDescription,
): Config = Validator().validate(sources, analyzers, reports)

private class Validator {
    private val problems = mutableListOf<String>()

    fun validate(
        sources: SourcesDescription,
        analyzers: AnalyzersDescription,
        reports: ReportsDescription,
    ): Config {
        checkNames("Источник", sources.sources.map { it.name })
        val sourceConfigs = sources.sources.mapNotNull {
            when (it) {
                is FileSourceDescription -> fileSource(it)
                is HttpSourceDescription -> httpSource(it)
            }
        }

        checkNames("Анализатор", analyzers.analyzers.map { it.name })
        analyzers.analyzers.forEach(::checkAnalyzer)

        checkNames("Отчёт", reports.reports.map { it.name })
        val inputs = sourceConfigs.filterIsInstance<FileSourceConfig>()
        val reportConfigs = reports.reports.mapNotNull { report(it, analyzers.analyzers, inputs) }

        if (problems.isNotEmpty()) throw ConfigurationException(problems.toList())
        return Config(sourceConfigs, analyzers.analyzers, reportConfigs)
    }

    private fun checkNames(kind: String, names: List<String>) {
        if (names.any { it.isBlank() }) problems += "$kind: имя не должно быть пустым"
        repeated(names).forEach { problems += "$kind '$it': имя используется повторно" }
    }

    private fun repeated(names: List<String>): Set<String> =
        names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys

    // --- Источники ---

    private fun fileSource(source: FileSourceDescription): FileSourceConfig? {
        val where = "Источник '${source.name}'"
        val path = required(where, "path", source.path)?.let { path(where, "path", it) }
        val mode = required(where, "mode", source.mode)
        val invalid = required(where, "invalid", source.invalid)
        if (path == null || mode == null || invalid == null) return null
        return FileSourceConfig(source.name, path, mode, invalid)
    }

    private fun httpSource(source: HttpSourceDescription): HttpSourceConfig? {
        val where = "Источник '${source.name}'"
        val url = required(where, "url", source.url)?.let { url(where, it) }
        val poll = positive(where, "poll", required(where, "poll", source.poll))
        val timeout = positive(where, "timeout", required(where, "timeout", source.timeout))
        val invalid = required(where, "invalid", source.invalid)
        val limit = required(where, "maxResponseBytes", source.maxResponseBytes)
        if (limit != null && limit <= 0) {
            problems += "$where, параметр maxResponseBytes: нужно положительное число, получено $limit"
        }

        if (source.retries.size > 1) problems += "$where, параметр retry: блок задан повторно"
        // Без блока retry повторы не выполняются.
        val retry = source.retries.firstOrNull() ?: RetryDescription(attempts = 0, delay = null)
        val attempts = required(where, "retry.attempts", retry.attempts)
        if (attempts != null && attempts < 0) {
            problems += "$where, параметр retry.attempts: число не может быть отрицательным, получено $attempts"
        }
        // Задержка не нужна, только если повторы запрещены.
        val delay = if (retry.delay == null && attempts == 0) Duration.ZERO
        else positive(where, "retry.delay", required(where, "retry.delay", retry.delay))

        if (url == null || poll == null || timeout == null || invalid == null ||
            limit == null || attempts == null || delay == null
        ) return null
        return HttpSourceConfig(source.name, url, poll, timeout, attempts, delay, limit, invalid)
    }

    private fun <T : Any> required(where: String, parameter: String, value: T?): T? {
        if (value == null) problems += "$where, параметр $parameter: обязательное значение не задано"
        return value
    }

    private fun positive(where: String, parameter: String, value: Duration?): Duration? {
        if (value != null && !value.isPositive()) {
            problems += "$where, параметр $parameter: нужен положительный интервал, получено $value"
        }
        return value
    }

    private fun path(where: String, parameter: String, value: String): Path? {
        if (value.isBlank()) {
            problems += "$where, параметр $parameter: путь не должен быть пустым"
            return null
        }
        return try {
            Path.of(value)
        } catch (e: InvalidPathException) {
            problems += "$where, параметр $parameter: некорректный путь (${e.message})"
            null
        }
    }

    private fun url(where: String, value: String): URI? {
        val problem = try {
            val uri = URI(value)
            when {
                uri.scheme?.lowercase() !in setOf("http", "https") -> "нужна схема http или https"
                uri.host == null -> "не указан хост"
                uri.port != -1 && uri.port !in 1..65535 -> "порт должен быть от 1 до 65535"
                uri.rawFragment != null -> "фрагмент (#...) не поддерживается"
                else -> return uri
            }
        } catch (e: URISyntaxException) {
            e.message
        }
        problems += "$where, параметр url: некорректный адрес '$value': $problem"
        return null
    }

    // --- Анализаторы ---

    private fun checkAnalyzer(analyzer: AnalyzerDescription) {
        val where = "Анализатор '${analyzer.name}'"
        checkNames("$where, правило", analyzer.rules.map { it.name })
        checkNames("$where, переменная", analyzer.variables.map { it.name })
        analyzer.rules.filter { it.actions.size != 1 }.forEach {
            problems += "$where, правило '${it.name}': нужен ровно один блок action, задано ${it.actions.size}"
        }
    }

    // --- Отчёты ---

    private fun report(
        report: ReportDescription,
        analyzers: List<AnalyzerDescription>,
        inputs: List<FileSourceConfig>,
    ): ReportConfig? {
        val where = "Отчёт '${report.name}'"

        val selected = single(where, "выбор анализаторов analyzers(...)", report.analyzers)?.let {
            checkSelection(where, "analyzers", it)
            when (it) {
                Selection.All -> analyzers
                is Selection.Names -> {
                    val byName = analyzers.associateBy { analyzer -> analyzer.name }
                    it.names.distinct().mapNotNull { name ->
                        byName[name].also { found ->
                            if (found == null) problems += "$where: неизвестный анализатор '$name'"
                        }
                    }
                }
            }
        }

        val variables = atMostOne(where, "variables", report.variables)
        if (variables is Selection.Names) selected.orEmpty().forEach { analyzer ->
            val known = analyzer.variables.map { it.name }.toSet()
            (variables.names.toSet() - known).forEach {
                problems += "$where: в анализаторе '${analyzer.name}' нет переменной '$it'"
            }
        }
        // Имена счётчиков заранее неизвестны: неиспользованный счётчик просто считается пустым.
        val counters = atMostOne(where, "counters", report.counters)

        val trigger = single(where, "условие every(...) или afterEach(...)", report.triggers)
        when (trigger) {
            is Trigger.Every -> positive(where, "every", trigger.interval)
            is Trigger.AfterEach -> if (trigger.records <= 0) {
                problems += "$where, параметр afterEach: нужно положительное число, получено ${trigger.records}"
            }
            null -> Unit
        }

        val target = when (val destination =
            single(where, "получатель stdout(), stderr() или file(...)", report.destinations)) {
            Destination.Stdout -> Target.Stdout
            Destination.Stderr -> Target.Stderr
            is Destination.File -> path(where, "file", destination.path)?.let { path ->
                inputs.filter { sameFile(it.path, path) }.forEach {
                    problems += "$where, параметр file: '$path' — входной файл источника '${it.name}'"
                }
                Target.File(canonical(path))
            }
            null -> null
        }

        if (selected == null || trigger == null || target == null) return null
        return ReportConfig(report.name, selected.map { it.name }.toSet(), variables, counters, trigger, target)
    }

    private fun <T : Any> single(where: String, what: String, values: List<T>): T? {
        when {
            values.isEmpty() -> problems += "$where: не задано: $what"
            values.size > 1 -> problems += "$where: задано несколько раз: $what"
        }
        return values.firstOrNull()
    }

    private fun atMostOne(where: String, parameter: String, values: List<Selection>): Selection? {
        if (values.size > 1) problems += "$where: выбор $parameter(...) задан несколько раз"
        return values.firstOrNull()?.also { checkSelection(where, parameter, it) }
    }

    private fun checkSelection(where: String, parameter: String, selection: Selection) {
        if (selection !is Selection.Names) return
        if (selection.names.isEmpty()) problems += "$where: пустой список имён в $parameter(...)"
        repeated(selection.names).forEach { problems += "$where: имя '$it' повторяется в $parameter(...)" }
    }
}

/** Путь, по которому сравниваем файлы: с раскрытыми ссылками, даже если самого файла ещё нет. */
private fun canonical(path: Path): Path {
    val absolute = path.toAbsolutePath().normalize()
    var existing: Path? = absolute
    while (existing != null) {
        try {
            return existing.toRealPath().resolve(existing.relativize(absolute)).normalize()
        } catch (_: IOException) {
            existing = existing.parent
        }
    }
    return absolute
}

private fun sameFile(first: Path, second: Path): Boolean =
    canonical(first) == canonical(second) || try {
        Files.isSameFile(first, second) // замечает и жёсткие ссылки
    } catch (_: IOException) {
        false
    }
