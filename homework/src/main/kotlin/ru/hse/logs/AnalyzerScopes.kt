package ru.hse.logs

class AnalyzerState(val config: AnalyzerConfig) {
    var processed: Long = 0

    private val variables: MutableMap<Variable<*>, Any> =
        config.variables.associateWithTo(LinkedHashMap()) { it.initial }
    private val counters = mutableMapOf<String, MutableMap<String, Long>>()

    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(variable: Variable<T>): T = (variables[variable] ?: unknown(variable)) as T

    operator fun <T : Any> set(variable: Variable<T>, value: T) {
        if (variable !in variables) unknown(variable)
        variables[variable] = value
    }

    fun increment(counter: String, key: String) {
        counters.getOrPut(counter) { mutableMapOf() }.merge(key, 1L, Long::plus)
    }

    fun variableValues(): Map<String, Any> = variables.entries.associate { it.key.name to it.value }
    fun counterNames(): List<String> = counters.keys.sorted()
    fun counterValues(counter: String): Map<String, Long> = counters[counter].orEmpty().toSortedMap()

    private fun unknown(variable: Variable<*>): Nothing =
        error("Переменная '${variable.name}' не объявлена в анализаторе '${config.name}'")
}

@LogDsl
class ConditionScope internal constructor(private val state: AnalyzerState, val R: Fields) {
    val <T : Any> Variable<T>.value: T get() = state[this]

    @Deprecated("print доступен только в action, BEGIN и END", level = DeprecationLevel.ERROR)
    @Suppress("UNUSED_PARAMETER")
    fun print(vararg values: Any?): Nothing = error("print здесь недоступен")
}

@LogDsl
sealed class StateScope(private val state: AnalyzerState, private val emit: (String) -> Unit) {
    var <T : Any> Variable<T>.value: T
        get() = state[this]
        set(newValue) {
            state[this] = newValue
        }

    fun countBy(counter: String, key: String) = state.increment(counter, key)

    fun print(vararg values: Any?) = emitLine(*values)

    fun report(counter: String) {
        state.counterValues(counter).forEach { (key, count) -> emitLine(counter, key, count) }
    }

    private fun emitLine(vararg values: Any?) {
        emit((listOf(state.config.name) + values.map(::display)).joinToString("\t"))
    }
}

class ActionScope internal constructor(state: AnalyzerState, val R: Fields, emit: (String) -> Unit) :
    StateScope(state, emit)

class LifecycleScope internal constructor(state: AnalyzerState, emit: (String) -> Unit) : StateScope(state, emit)

internal fun display(value: Any?): String = when (value) {
    is FieldValue.Text -> value.value
    is FieldValue.Number -> value.value.toString()
    is FieldValue.Logical -> value.value.toString()
    FieldValue.Null -> "null"
    else -> value.toString()
}
