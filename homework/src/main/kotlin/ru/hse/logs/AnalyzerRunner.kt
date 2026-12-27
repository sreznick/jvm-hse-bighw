package ru.hse.logs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.selects.select

class ProcessingException(message: String, cause: Throwable? = null) : Exception(message, cause)

class AnalyzerRunner(
    private val config: AnalyzerConfig,
    reports: List<ReportConfig>,
    private val records: ReceiveChannel<LogRecord>,
    private val output: SendChannel<OutputMessage>,
) {
    private val state = AnalyzerState(config)
    private val snapshotRequests = Channel<SnapshotRequest>()

    private val countedReports = reports.filter { it.includes(config.name) && it.trigger is Trigger.AfterEach }

    private var pending = mutableListOf<String>()

    val initialized = CompletableDeferred<Unit>()

    suspend fun run() {
        runLifecycle(config.begin, "BEGIN")
        initialized.complete(Unit)

        var hasInput = true
        while (hasInput) {
            select<Unit> {
                snapshotRequests.onReceive { request ->
                    sendSnapshot(request.report)
                    request.sent.complete(Unit)
                }
                records.onReceiveCatching { result ->
                    val record = result.getOrNull()
                    if (record == null) hasInput = false else process(record)
                }
            }
        }

        runLifecycle(config.end, "END")
    }

    suspend fun requestSnapshot(report: ReportConfig) {
        val request = SnapshotRequest(report)
        snapshotRequests.send(request)
        request.sent.await()
    }

    private suspend fun runLifecycle(blocks: List<LifecycleScope.() -> Unit>, stage: String) {
        val scope = LifecycleScope(state, ::emit)
        for (block in blocks) {
            userCode({ "этап $stage" }) { scope.block() }
            flush()
        }
    }

    private suspend fun process(record: LogRecord) {
        val condition = ConditionScope(state, record.fields)
        val action = ActionScope(state, record.fields, ::emit)
        for (rule in config.rules) {
            userCode({ "правило '${rule.name}', ${record.describe()}" }) {
                if (rule.condition(condition)) rule.action(action)
            }
        }
        state.processed++
        flush()
        for (report in countedReports) {
            val trigger = report.trigger as Trigger.AfterEach
            if (state.processed % trigger.records == 0L) sendSnapshot(report)
        }
    }

    private suspend fun sendSnapshot(report: ReportConfig) {
        output.send(OutputMessage(report.destination, formatSnapshot(report, state)))
    }

    private inline fun userCode(place: () -> String, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            throw ProcessingException("Анализатор '${config.name}', ${place()}: ${e.message ?: e}", e)
        }
    }

    private fun emit(line: String) {
        pending += line
    }

    private suspend fun flush() {
        if (pending.isEmpty()) return
        output.send(OutputMessage(Destination.Stdout, pending))
        pending = mutableListOf()
    }
}

internal fun LogRecord.describe(): String = describeRecord(source, number, line)

internal fun describeRecord(source: String, number: Long, line: Long?): String =
    "источник '$source', запись $number" + if (line == null) "" else " (строка $line)"
