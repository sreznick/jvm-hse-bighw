package ru.hse.logs

class Variable<T : Any> internal constructor(val name: String, val initial: T)

class RuleConfig(
    val name: String,
    val condition: ConditionScope.() -> Boolean,
    val action: ActionScope.() -> Unit,
)

class AnalyzerConfig(
    val name: String,
    val variables: List<Variable<*>>,
    val begin: List<LifecycleScope.() -> Unit>,
    val rules: List<RuleConfig>,
    val end: List<LifecycleScope.() -> Unit>,
)

fun analyzers(block: AnalyzersBuilder.() -> Unit): List<AnalyzerConfig> = AnalyzersBuilder().apply(block).build()

@LogDsl
class AnalyzersBuilder internal constructor() {
    private val analyzers = mutableListOf<AnalyzerConfig>()

    fun analyzer(name: String, block: AnalyzerBuilder.() -> Unit) {
        analyzers += AnalyzerBuilder(name).apply(block).build()
    }

    internal fun build(): List<AnalyzerConfig> = analyzers.toList()
}

@LogDsl
class AnalyzerBuilder internal constructor(private val name: String) {
    private val variables = mutableListOf<Variable<*>>()
    private val begin = mutableListOf<LifecycleScope.() -> Unit>()
    private val rules = mutableListOf<RuleBuilder>()
    private val end = mutableListOf<LifecycleScope.() -> Unit>()

    fun variable(name: String, initial: String): Variable<String> = register(Variable(name, initial))
    fun variable(name: String, initial: Boolean): Variable<Boolean> = register(Variable(name, initial))
    fun <N : Number> variable(name: String, initial: N): Variable<N> = register(Variable(name, initial))

    fun BEGIN(block: LifecycleScope.() -> Unit) {
        begin += block
    }

    fun END(block: LifecycleScope.() -> Unit) {
        end += block
    }

    fun on(name: String): RuleBuilder = on(name) { true }

    fun on(name: String, condition: ConditionScope.() -> Boolean): RuleBuilder =
        RuleBuilder(name, condition).also { rules += it }

    @Deprecated("print доступен только в action, BEGIN и END", level = DeprecationLevel.ERROR)
    @Suppress("UNUSED_PARAMETER")
    fun print(vararg values: Any?): Nothing = error("print здесь недоступен")

    private fun <T : Any> register(variable: Variable<T>): Variable<T> = variable.also { variables += it }

    internal fun build() = AnalyzerConfig(
        name = name,
        variables = variables.toList(),
        begin = begin.toList(),
        rules = rules.map { it.build(name) },
        end = end.toList(),
    )
}

class RuleBuilder internal constructor(
    private val name: String,
    private val condition: ConditionScope.() -> Boolean,
) {
    private var action: (ActionScope.() -> Unit)? = null

    infix fun action(block: ActionScope.() -> Unit) {
        action = block
    }

    internal fun build(analyzer: String) = RuleConfig(
        name = name,
        condition = condition,
        action = action ?: throw ConfigException("Анализатор '$analyzer', правило '$name': не задан блок action"),
    )
}
