@file:Suppress("PropertyName")

package ru.hse.logs.dsl

import ru.hse.logs.model.LogRecord

/**
 * Ссылка на переменную анализатора. Самого значения здесь нет: оно принадлежит конкретному запуску
 * и доступно через `value` только внутри BEGIN, END, условий (чтение) и действий.
 */
class Variable<T : Any> internal constructor(val name: String, val initial: T)

/** Контекст условия: текущая запись и чтение переменных. Изменять состояние и выводить нельзя. */
@LogDsl
interface ConditionContext {
    val R: LogRecord
    val <T : Any> Variable<T>.value: T

    // Без этого объявления вызов print("...") в условии незаметно попал бы в kotlin.io.print.
    @Deprecated(PRINT_UNAVAILABLE, level = DeprecationLevel.ERROR)
    fun print(vararg values: Any?): Nothing = error(PRINT_UNAVAILABLE)
}

/** Операции с состоянием и выводом, общие для действий, BEGIN и END. */
@LogDsl
interface StateContext {
    var <T : Any> Variable<T>.value: T

    /** Увеличивает на единицу значение ключа [key] в счётчике [counter]. */
    fun countBy(counter: String, key: String)

    /** Выводит одну строку: имя анализатора и значения через табуляцию. */
    fun print(vararg values: Any?)

    /** Выводит счётчик: по строке на ключ в порядке сортировки ключей. */
    fun report(counter: String)
}

/** Контекст действия: состояние, вывод и текущая запись. */
@LogDsl
interface ActionContext : StateContext {
    val R: LogRecord
}

/** Контекст BEGIN. Текущей записи нет. */
@LogDsl
interface BeginContext : StateContext

/** Контекст END. Текущей записи нет. */
@LogDsl
interface EndContext : StateContext

internal const val PRINT_UNAVAILABLE = "print доступен только в action, BEGIN и END"
