package ru.hse.logs.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ru.hse.logs.dsl.AnalyzersDescription
import ru.hse.logs.dsl.ReportsDescription
import ru.hse.logs.dsl.SourcesDescription
import ru.hse.logs.dsl.reports
import ru.hse.logs.model.ConfigurationException
import ru.hse.logs.model.LogAnalyzerException
import ru.hse.logs.output.Sinks
import ru.hse.logs.source.FileSource
import ru.hse.logs.source.HttpSource
import ru.hse.logs.source.RecordEmitter
import java.io.OutputStream
import java.net.http.HttpClient
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Проверяет конфигурацию и обрабатывает источники до их завершения, ошибки или отмены корутины.
 * Описания не изменяются: каждый вызов начинает с начального состояния.
 *
 * @throws ConfigurationException если конфигурация некорректна (ничего ещё не открыто)
 * @throws LogAnalyzerException при ошибке источника, правила или вывода
 */
suspend fun processLogs(
    sources: SourcesDescription,
    analyzers: AnalyzersDescription,
    reports: ReportsDescription = reports { },
    stdout: OutputStream = System.out,
    stderr: OutputStream = System.err,
) {
    val config = validate(sources, analyzers, reports)
    // Каждая корутина запуска может занять поток блокирующим вызовом (чтение, запись, код правила), поэтому
    // потоков столько же, сколько корутин. Их число зависит от конфигурации, но не от объёма данных.
    val coroutines = config.sources.size + config.analyzers.size * (1 + config.reports.size) + config.reports.size + 3
    withContext(Dispatchers.IO.limitedParallelism(coroutines)) {
        Sinks.open(config.reports.map { it.target }, stdout, stderr).use { sinks ->
            withHttpClient(config) { client -> LogProcessor(config, sinks, client).run() }
        }
    }
}

private suspend fun withHttpClient(config: Config, block: suspend (HttpClient?) -> Unit) {
    if (config.sources.none { it is HttpSourceConfig }) return block(null)
    val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    try {
        block(client)
    } finally {
        client.shutdownNow()
    }
}

private class LogProcessor(private val config: Config, private val sinks: Sinks, private val client: HttpClient?) {
    private val runners = config.analyzers.map { AnalyzerRunner(it, config.reports, sinks) }

    /**
     * Этапы разделены вложенными coroutineScope: следующий начинается, когда закончились все корутины
     * предыдущего, а ошибка любой корутины отменяет остальные и выходит наружу.
     */
    suspend fun run() = coroutineScope {
        val writers = sinks.all.map { sink -> launch { sink.run() } }
        try {
            forEachRunner { it.begin() }
            processInput()
            forEachRunner { it.end() }
        } catch (e: Throwable) {
            // Перед ошибкой стараемся показать уже полученные результаты, но недолго. При отмене не ждём.
            if (e !is CancellationException) withTimeoutOrNull(DRAIN_TIMEOUT) {
                sinks.all.forEach { it.complete() }
                writers.joinAll()
            }
            throw e
        }
        sinks.all.forEach { it.complete() }
    }

    private suspend fun forEachRunner(block: suspend (AnalyzerRunner) -> Unit) = coroutineScope {
        runners.forEach { launch { block(it) } }
    }

    private suspend fun processInput() = coroutineScope {
        runners.forEach { launch { it.process() } }
        val timers = launch { startTimers() }
        coroutineScope { config.sources.forEach { launch { runSource(it) } } }
        // Вход закончен: новых периодических отчётов не будет, но принятые записи анализаторы доработают.
        timers.cancel()
        runners.forEach { it.inputCompleted() }
    }

    private suspend fun runSource(source: SourceConfig) {
        val emitter = RecordEmitter(source.name, source.invalid, runners, sinks.stderr)
        when (source) {
            is FileSourceConfig -> FileSource(source, emitter).run()
            is HttpSourceConfig -> HttpSource(source, checkNotNull(client), emitter).run()
        }
    }

    /** У каждой пары «отчёт — анализатор» свой таймер: занятый анализатор не задерживает отчёты остальных. */
    private suspend fun startTimers() = coroutineScope {
        for (runner in runners) for ((report, trigger) in runner.periodicReports) {
            launch { every(trigger.interval) { runner.requestSnapshot(report) } }
        }
    }

    private suspend fun every(interval: Duration, block: suspend () -> Unit) {
        val start = TimeSource.Monotonic.markNow()
        var next = interval
        while (true) {
            delay(next - start.elapsedNow())
            block()
            // Срабатывания, пропущенные за время ожидания, сливаются в одно.
            next = maxOf(next + interval, start.elapsedNow())
        }
    }

    private companion object {
        val DRAIN_TIMEOUT = 1.seconds
    }
}
