package ru.hse.logs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

class SnapshotRequest(val report: ReportConfig) {
    val sent = CompletableDeferred<Unit>()
}

suspend fun requestPeriodically(report: ReportConfig, trigger: Trigger.Every, analyzers: List<AnalyzerRunner>) {
    while (true) {
        delay(trigger.interval)
        for (analyzer in analyzers) analyzer.requestSnapshot(report)
    }
}

fun ReportConfig.includes(analyzer: String): Boolean = when (analyzers) {
    Selection.All -> true
    is Selection.Names -> analyzer in analyzers.names
}

fun formatSnapshot(report: ReportConfig, state: AnalyzerState): List<String> = buildList {
    fun line(vararg values: Any) {
        add((listOf(report.name, state.config.name) + values).joinToString("\t"))
    }

    line("records", state.processed)

    val variables = state.variableValues()
    for (name in report.variables.names(all = variables.keys)) {
        line("variable", name, variables.getValue(name))
    }
    for (name in report.counters.names(all = state.counterNames())) {
        val values = state.counterValues(name)
        if (values.isEmpty()) line("counter", name, "(пусто)")
        values.forEach { (key, count) -> line("counter", name, key, count) }
    }
}

private fun Selection?.names(all: Collection<String>): Collection<String> = when (this) {
    null -> emptyList()
    Selection.All -> all
    is Selection.Names -> names
}
