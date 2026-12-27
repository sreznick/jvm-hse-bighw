package ru.hse.logs

import java.io.IOException
import java.io.PrintStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

private const val CHANNEL_CAPACITY = 64

class Pipeline(
    val sources: List<SourceConfig>,
    val analyzers: List<AnalyzerConfig>,
    val reports: List<ReportConfig> = emptyList(),
)

suspend fun runPipeline(pipeline: Pipeline, stdout: PrintStream = System.out, stderr: PrintStream = System.err) {
    validate(pipeline)
    OutputWriter(stdout, stderr, pipeline.reports).use { writer ->
        coroutineScope { process(pipeline, writer) }
    }
}

private suspend fun CoroutineScope.process(pipeline: Pipeline, writer: OutputWriter) {
    val output = Channel<OutputMessage>(CHANNEL_CAPACITY)
    launch(Dispatchers.IO) { writer.run(output) }

    val inboxes = pipeline.analyzers.map { Channel<LogRecord>(CHANNEL_CAPACITY) }
    val runners = pipeline.analyzers.zip(inboxes) { config, inbox ->
        AnalyzerRunner(config, pipeline.reports, inbox, output)
    }
    val analyzers = runners.map { launch(Dispatchers.Default) { it.run() } }

    val timers = launch {
        runners.forEach { it.initialized.await() }
        for (report in pipeline.reports) {
            val trigger = report.trigger as? Trigger.Every ?: continue
            val selected = pipeline.analyzers.zip(runners).filter { (config, _) -> report.includes(config.name) }
            launch { requestPeriodically(report, trigger, selected.map { it.second }) }
        }
    }

    val sources = pipeline.sources.map { source ->
        launch(Dispatchers.IO) { readSource(source, inboxes, output) }
    }

    sources.joinAll()
    timers.cancelAndJoin()
    inboxes.forEach { it.close() }
    analyzers.joinAll()
    output.close()
}

private suspend fun readSource(
    source: SourceConfig,
    inboxes: List<SendChannel<LogRecord>>,
    output: SendChannel<OutputMessage>,
) {
    suspend fun accept(number: Long, line: Long?, parse: () -> Fields) {
        val fields = parseOrSkip(source, number, line, output, parse) ?: return
        val record = LogRecord(source.name, number, line, fields)
        inboxes.forEach { it.send(record) }
    }

    when (source) {
        is FileSourceConfig -> try {
            readFileLines(source) { number, text -> accept(number, line = number) { parseRecord(text) } }
        } catch (e: IOException) {
            throw ProcessingException("Источник '${source.name}': ошибка чтения файла ${source.path}: ${e.message}", e)
        }
        is HttpSourceConfig -> {
            val http = HttpSource(source) { warning ->
                output.send(OutputMessage(Destination.Stderr, listOf("Источник '${source.name}': $warning")))
            }
            http.readRecords { number, record -> accept(number, line = null) { parseRecord(record) } }
        }
    }
}

private suspend fun parseOrSkip(
    source: SourceConfig,
    number: Long,
    line: Long?,
    output: SendChannel<OutputMessage>,
    parse: () -> Fields,
): Fields? = try {
    parse()
} catch (e: InvalidRecordException) {
    val place = describeRecord(source.name, number, line)
    if (source.invalid == InvalidPolicy.FAIL) {
        throw ProcessingException("Некорректная запись, $place: ${e.message}", e)
    }
    output.send(OutputMessage(Destination.Stderr, listOf("Запись пропущена, $place: ${e.message}")))
    null
}
