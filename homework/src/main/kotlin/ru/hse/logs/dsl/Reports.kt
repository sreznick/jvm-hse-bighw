@file:Suppress("PropertyName")

package ru.hse.logs.dsl

import kotlin.time.Duration

class ReportsDescription internal constructor(val reports: List<ReportDescription>)

/**
 * Настройки отчёта в том виде, в каком их объявили. Списки сохраняют и повторные вызовы,
 * чтобы валидация могла о них сообщить.
 */
class ReportDescription internal constructor(
    val name: String,
    val analyzers: List<Selection>,
    val variables: List<Selection>,
    val counters: List<Selection>,
    val triggers: List<Trigger>,
    val destinations: List<Destination>,
)

sealed interface Selection {
    data object All : Selection
    data class Names(val names: List<String>) : Selection
}

sealed interface Trigger {
    data class Every(val interval: Duration) : Trigger
    data class AfterEach(val records: Long) : Trigger
}

sealed interface Destination {
    data object Stdout : Destination
    data object Stderr : Destination
    data class File(val path: String) : Destination
}

fun reports(block: ReportsBuilder.() -> Unit): ReportsDescription = ReportsBuilder().apply(block).build()

@LogDsl
class ReportsBuilder internal constructor() {
    private val reports = mutableListOf<ReportDescription>()

    fun report(name: String, block: ReportBuilder.() -> Unit) {
        reports += ReportBuilder(name).apply(block).build()
    }

    internal fun build() = ReportsDescription(reports.toList())
}

@LogDsl
class ReportBuilder internal constructor(private val name: String) {
    private val analyzers = mutableListOf<Selection>()
    private val variables = mutableListOf<Selection>()
    private val counters = mutableListOf<Selection>()
    private val triggers = mutableListOf<Trigger>()
    private val destinations = mutableListOf<Destination>()

    /** Отдельный тип не даёт смешать ALL со списком имён: такой вызов не компилируется. */
    val ALL: Selection.All get() = Selection.All

    fun analyzers(all: Selection.All) { analyzers += all }
    fun analyzers(vararg names: String) { analyzers += Selection.Names(names.toList()) }

    fun variables(all: Selection.All) { variables += all }
    fun variables(vararg names: String) { variables += Selection.Names(names.toList()) }

    fun counters(all: Selection.All) { counters += all }
    fun counters(vararg names: String) { counters += Selection.Names(names.toList()) }

    fun every(interval: Duration) { triggers += Trigger.Every(interval) }
    fun afterEach(records: Long) { triggers += Trigger.AfterEach(records) }
    fun afterEach(records: Int) = afterEach(records.toLong())

    fun stdout() { destinations += Destination.Stdout }
    fun stderr() { destinations += Destination.Stderr }
    fun file(path: String) { destinations += Destination.File(path) }

    internal fun build() = ReportDescription(
        name, analyzers.toList(), variables.toList(), counters.toList(), triggers.toList(), destinations.toList(),
    )
}
