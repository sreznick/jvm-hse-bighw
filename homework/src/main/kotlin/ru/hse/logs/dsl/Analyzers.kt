@file:Suppress("FunctionName")

package ru.hse.logs.dsl

class AnalyzersDescription internal constructor(val analyzers: List<AnalyzerDescription>)

/** Неизменяемое описание анализатора. Рабочее состояние создаётся отдельно для каждого запуска. */
class AnalyzerDescription internal constructor(
    val name: String,
    val variables: List<Variable<*>>,
    val begin: List<BeginContext.() -> Unit>,
    val rules: List<RuleDescription>,
    val end: List<EndContext.() -> Unit>,
)

/** [condition] равно null для правила без условия; [actions] проверяется при валидации: нужен ровно один. */
class RuleDescription internal constructor(
    val name: String,
    val condition: (ConditionContext.() -> Boolean)?,
    val actions: List<ActionContext.() -> Unit>,
)

fun analyzers(block: AnalyzersBuilder.() -> Unit): AnalyzersDescription = AnalyzersBuilder().apply(block).build()

@LogDsl
class AnalyzersBuilder internal constructor() {
    private val analyzers = mutableListOf<AnalyzerDescription>()

    fun analyzer(name: String, block: AnalyzerBuilder.() -> Unit) {
        analyzers += AnalyzerBuilder(name).apply(block).build()
    }

    @Deprecated(PRINT_UNAVAILABLE, level = DeprecationLevel.ERROR)
    fun print(vararg values: Any?): Nothing = error(PRINT_UNAVAILABLE)

    internal fun build() = AnalyzersDescription(analyzers.toList())
}

@LogDsl
class AnalyzerBuilder internal constructor(private val name: String) {
    private val variables = mutableListOf<Variable<*>>()
    private val begin = mutableListOf<BeginContext.() -> Unit>()
    private val rules = mutableListOf<RuleBuilder>()
    private val end = mutableListOf<EndContext.() -> Unit>()

    // Перегрузки вместо одного обобщённого метода: тип начального значения проверяет компилятор.
    fun variable(name: String, initial: String): Variable<String> = register(name, initial)
    fun variable(name: String, initial: Int): Variable<Int> = register(name, initial)
    fun variable(name: String, initial: Long): Variable<Long> = register(name, initial)
    fun variable(name: String, initial: Float): Variable<Float> = register(name, initial)
    fun variable(name: String, initial: Double): Variable<Double> = register(name, initial)
    fun variable(name: String, initial: Boolean): Variable<Boolean> = register(name, initial)

    private fun <T : Any> register(name: String, initial: T): Variable<T> =
        Variable(name, initial).also { variables += it }

    fun BEGIN(block: BeginContext.() -> Unit) {
        begin += block
    }

    fun END(block: EndContext.() -> Unit) {
        end += block
    }

    /** Правило для каждой записи: `on("all") action { ... }`. */
    fun on(name: String): RuleBuilder = RuleBuilder(name, null).also { rules += it }

    /** Правило с условием: `on("name") { условие } action { ... }`. */
    fun on(name: String, condition: ConditionContext.() -> Boolean): RuleBuilder =
        RuleBuilder(name, condition).also { rules += it }

    @Deprecated(PRINT_UNAVAILABLE, level = DeprecationLevel.ERROR)
    fun print(vararg values: Any?): Nothing = error(PRINT_UNAVAILABLE)

    internal fun build() =
        AnalyzerDescription(name, variables.toList(), begin.toList(), rules.map { it.build() }, end.toList())
}

@LogDsl
class RuleBuilder internal constructor(
    private val name: String,
    private val condition: (ConditionContext.() -> Boolean)?,
) {
    private val actions = mutableListOf<ActionContext.() -> Unit>()

    infix fun action(block: ActionContext.() -> Unit) {
        actions += block
    }

    internal fun build() = RuleDescription(name, condition, actions.toList())
}
