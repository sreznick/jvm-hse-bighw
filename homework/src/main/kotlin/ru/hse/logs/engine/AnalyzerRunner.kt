package ru.hse.logs.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import ru.hse.logs.dsl.AnalyzerDescription
import ru.hse.logs.dsl.Trigger
import ru.hse.logs.model.AnalyzerException
import ru.hse.logs.model.LogRecord
import ru.hse.logs.output.Sinks

/**
 * Исполняет один анализатор. Состояние меняет только корутина [process], а запросы снимков приходят
 * сообщениями и обслуживаются между записями, поэтому блокировки не нужны, а снимок всегда согласован.
 */
internal class AnalyzerRunner(
    private val analyzer: AnalyzerDescription,
    reports: List<ReportConfig>,
    private val sinks: Sinks,
) {
    private sealed interface Message
    private class Process(val record: LogRecord) : Message
    private class Barrier(val reached: CompletableDeferred<Unit>) : Message
    private class SnapshotRequest(val report: ReportConfig, val done: CompletableDeferred<Unit>)

    private val state = AnalyzerState(analyzer, sinks.stdout)
    private val input = Channel<Message>(INPUT_CAPACITY)
    private val snapshotRequests = Channel<SnapshotRequest>(Channel.RENDEZVOUS)

    private val ownReports = reports.filter { analyzer.name in it.analyzers }
    private val countReports = ownReports.mapNotNull { report ->
        (report.trigger as? Trigger.AfterEach)?.let { it.records to report }
    }
    val periodicReports: List<Pair<ReportConfig, Trigger.Every>> = ownReports.mapNotNull { report ->
        (report.trigger as? Trigger.Every)?.let { report to it }
    }

    /** Ставит запись в очередь; при заполненной очереди ждёт. */
    suspend fun submit(record: LogRecord) = input.send(Process(record))

    /** Ждёт, пока будут обработаны все записи, поставленные в очередь раньше этого вызова. */
    suspend fun awaitProcessed() {
        val reached = CompletableDeferred<Unit>()
        input.send(Barrier(reached))
        reached.await()
    }

    fun inputCompleted() {
        input.close()
    }

    /** Просит снимок и ждёт, пока анализатор сформирует его и поставит в очередь получателя. */
    suspend fun requestSnapshot(report: ReportConfig) {
        val done = CompletableDeferred<Unit>()
        snapshotRequests.send(SnapshotRequest(report, done))
        done.await()
    }

    suspend fun begin() = runStage("инициализация (BEGIN)", analyzer.begin.map { { it(state.begin) } })

    suspend fun end() = runStage("завершение (END)", analyzer.end.map { { it(state.end) } })

    private suspend fun runStage(stage: String, blocks: List<() -> Unit>) =
        runUserCode(record = null, stage = { stage }) { blocks.forEach { it() } }

    /** Обрабатывает записи до закрытия входа. */
    suspend fun process() {
        var open = true
        while (open) {
            select<Unit> {
                // select проверяет ветки по порядку: поток записей не заслоняет запросы отчётов.
                snapshotRequests.onReceive {
                    sendSnapshot(it.report)
                    it.done.complete(Unit)
                }
                input.onReceiveCatching { received ->
                    when (val message = received.getOrNull()) {
                        null -> open = false
                        is Process -> process(message.record)
                        is Barrier -> message.reached.complete(Unit)
                    }
                }
            }
        }
    }

    private suspend fun process(record: LogRecord) {
        var rule = ""
        runUserCode(record, stage = { "правило '$rule'" }) {
            val conditionContext = state.condition(record)
            val actionContext = state.action(record)
            for (description in analyzer.rules) {
                rule = description.name
                val condition = description.condition
                if (condition == null || conditionContext.condition()) description.actions.single()(actionContext)
            }
        }
        state.recordProcessed()
        for ((n, report) in countReports) if (state.processed % n == 0L) sendSnapshot(report)
    }

    private suspend fun sendSnapshot(report: ReportConfig) = sinks[report.target].send(state.snapshot(report))

    /**
     * Выполняет пользовательский код так, чтобы при отмене его можно было прервать, и добавляет к ошибке
     * место возникновения. Ловим Throwable: TODO() и AssertionError — тоже ошибки правила.
     */
    private suspend fun runUserCode(record: LogRecord?, stage: () -> String, block: () -> Unit) {
        var failure: Throwable? = null
        runInterruptible {
            try {
                block()
            } catch (e: Throwable) {
                failure = e
            }
        }
        currentCoroutineContext().ensureActive() // исключение из-за отмены — не ошибка правила
        failure?.let { throw AnalyzerException(analyzer.name, stage(), record, it) }
    }

    private companion object {
        const val INPUT_CAPACITY = 64
    }
}
