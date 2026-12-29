package ru.hse.logs.engine

import ru.hse.logs.dsl.*
import ru.hse.logs.model.LogRecord
import ru.hse.logs.output.Sink
import ru.hse.logs.output.line
import java.util.IdentityHashMap

/**
 * Рабочее состояние анализатора в одном запуске. Принадлежит корутине [AnalyzerRunner];
 * другие части программы получают только готовые снимки.
 */
internal class AnalyzerState(private val analyzer: AnalyzerDescription, private val results: Sink) {
    var processed = 0L
        private set
    private val values = IdentityHashMap<Variable<*>, Any>().apply {
        analyzer.variables.forEach { put(it, it.initial) }
    }
    private val counters = HashMap<String, HashMap<String, Long>>()

    fun recordProcessed() {
        processed++
    }

    fun condition(record: LogRecord): ConditionContext = Condition(record)
    fun action(record: LogRecord): ActionContext = Action(record)
    val begin: BeginContext = object : State(), BeginContext {}
    val end: EndContext = object : State(), EndContext {}

    /** Снимок сразу превращается в текст и потому не зависит от дальнейших изменений состояния. */
    fun snapshot(report: ReportConfig): String = buildString {
        val name = analyzer.name
        append(line(report.name, name, "processed", processed))

        val variables = when (val selection = report.variables) {
            null -> emptyList()
            Selection.All -> analyzer.variables
            is Selection.Names -> selection.names.map { n -> analyzer.variables.first { it.name == n } }
        }
        variables.forEach { append(line(report.name, name, "variable", it.name, values.getValue(it))) }

        val selected = when (val selection = report.counters) {
            null -> emptyList()
            Selection.All -> counters.keys.sorted()
            is Selection.Names -> selection.names
        }
        selected.forEach { counter ->
            val entries = sortedEntries(counter)
            if (entries.isEmpty()) append(line(report.name, name, "counter", counter, "(empty)"))
            entries.forEach { (key, count) -> append(line(report.name, name, "counter", counter, key, count)) }
        }
    }

    private fun sortedEntries(counter: String): List<Map.Entry<String, Long>> =
        counters[counter].orEmpty().entries.sortedBy { it.key }

    @Suppress("UNCHECKED_CAST") // тип значения гарантирован типом Variable<T> при записи
    private fun <T : Any> read(variable: Variable<T>): T = checkOwned(variable) as T

    private fun checkOwned(variable: Variable<*>): Any = checkNotNull(values[variable]) {
        "Переменная '${variable.name}' не принадлежит анализатору '${analyzer.name}'"
    }

    private inner class Condition(override val R: LogRecord) : ConditionContext {
        override val <T : Any> Variable<T>.value: T get() = read(this)
    }

    private inner class Action(override val R: LogRecord) : State(), ActionContext

    private open inner class State : StateContext {
        override var <T : Any> Variable<T>.value: T
            get() = read(this)
            set(new) {
                checkOwned(this)
                values[this] = new
            }

        override fun countBy(counter: String, key: String) {
            counters.getOrPut(counter) { HashMap() }.merge(key, 1L, Long::plus)
        }

        override fun print(vararg values: Any?) = results.sendBlocking(line(listOf(analyzer.name, *values)))

        override fun report(counter: String) = sortedEntries(counter).forEach { (key, count) ->
            results.sendBlocking(line(analyzer.name, counter, key, count))
        }
    }
}
