package ru.hse.logs.source

import kotlinx.serialization.json.JsonElement
import ru.hse.logs.dsl.InvalidPolicy
import ru.hse.logs.engine.AnalyzerRunner
import ru.hse.logs.model.LogRecord
import ru.hse.logs.model.SourceException
import ru.hse.logs.output.Sink
import ru.hse.logs.output.line

/** Нумерует записи одного источника, применяет политику `invalid` и раздаёт записи всем анализаторам. */
internal class RecordEmitter(
    private val source: String,
    private val policy: InvalidPolicy,
    private val analyzers: List<AnalyzerRunner>,
    private val diagnostics: Sink,
) {
    private var number = 0L

    /** [element] вызывается здесь, чтобы ошибка разбора JSON тоже попала под политику источника. */
    suspend fun emit(line: Long? = null, element: () -> JsonElement) {
        number++
        val record = try {
            LogRecord(source, number, line, parseFields(element()))
        } catch (e: InvalidDataException) {
            val problem = "некорректная запись $number" + (line?.let { ", строка $it" } ?: "") + ": ${e.message}"
            if (policy == InvalidPolicy.FAIL) throw SourceException(source, problem, e)
            diagnose("$problem; запись пропущена")
            return
        }
        analyzers.forEach { it.submit(record) }
    }

    suspend fun awaitProcessed() = analyzers.forEach { it.awaitProcessed() }

    suspend fun diagnose(message: String) = diagnostics.send(line("Источник '$source': $message"))
}
