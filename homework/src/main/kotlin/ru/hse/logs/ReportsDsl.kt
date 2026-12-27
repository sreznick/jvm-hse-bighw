package ru.hse.logs

import kotlin.time.Duration

sealed interface Selection {
    data object All : Selection
    data class Names(val names: List<String>) : Selection
}

sealed interface Trigger {
    data class Every(val interval: Duration) : Trigger
    data class AfterEach(val records: Int) : Trigger
}

sealed interface Destination {
    data object Stdout : Destination
    data object Stderr : Destination
    data class File(val path: String) : Destination
}

data class ReportConfig(
    val name: String,
    val analyzers: Selection,
    val variables: Selection?,
    val counters: Selection?,
    val trigger: Trigger,
    val destination: Destination,
)

fun reports(block: ReportsBuilder.() -> Unit): List<ReportConfig> = ReportsBuilder().apply(block).build()

@LogDsl
class ReportsBuilder internal constructor() {
    private val reports = mutableListOf<ReportConfig>()

    fun report(name: String, block: ReportBuilder.() -> Unit) {
        reports += ReportBuilder(name).apply(block).build()
    }

    internal fun build(): List<ReportConfig> = reports.toList()
}

@LogDsl
class ReportBuilder internal constructor(private val name: String) {
    val ALL = Selection.All

    private var analyzers: Selection? = null
    private var variables: Selection? = null
    private var counters: Selection? = null
    private var trigger: Trigger? = null
    private var destination: Destination? = null

    fun analyzers(all: Selection.All) = selectAnalyzers(all)
    fun analyzers(first: String, vararg rest: String) = selectAnalyzers(Selection.Names(listOf(first, *rest)))

    fun variables(all: Selection.All) = selectVariables(all)
    fun variables(first: String, vararg rest: String) = selectVariables(Selection.Names(listOf(first, *rest)))

    fun counters(all: Selection.All) = selectCounters(all)
    fun counters(first: String, vararg rest: String) = selectCounters(Selection.Names(listOf(first, *rest)))

    fun every(interval: Duration) = selectTrigger(Trigger.Every(interval))
    fun afterEach(records: Int) = selectTrigger(Trigger.AfterEach(records))

    fun stdout() = selectDestination(Destination.Stdout)
    fun stderr() = selectDestination(Destination.Stderr)
    fun file(path: String) = selectDestination(Destination.File(path))

    private fun selectAnalyzers(value: Selection) {
        checkFirst(analyzers, "выбор анализаторов")
        analyzers = value
    }

    private fun selectVariables(value: Selection) {
        checkFirst(variables, "выбор переменных")
        variables = value
    }

    private fun selectCounters(value: Selection) {
        checkFirst(counters, "выбор счётчиков")
        counters = value
    }

    private fun selectTrigger(value: Trigger) {
        checkFirst(trigger, "условие every/afterEach")
        trigger = value
    }

    private fun selectDestination(value: Destination) {
        checkFirst(destination, "получатель stdout/stderr/file")
        destination = value
    }

    private fun checkFirst(previous: Any?, setting: String) {
        if (previous != null) throw ConfigException("Отчёт '$name': $setting задаётся только один раз")
    }

    private fun missing(setting: String): Nothing = throw ConfigException("Отчёт '$name': не задано: $setting")

    internal fun build() = ReportConfig(
        name = name,
        analyzers = analyzers ?: missing("выбор анализаторов"),
        variables = variables,
        counters = counters,
        trigger = trigger ?: missing("условие every/afterEach"),
        destination = destination ?: missing("получатель stdout/stderr/file"),
    )
}
