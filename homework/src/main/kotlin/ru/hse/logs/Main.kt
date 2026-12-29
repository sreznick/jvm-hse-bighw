package ru.hse.logs

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import ru.hse.logs.demo.Demo
import ru.hse.logs.demo.DemoSettings
import ru.hse.logs.demo.demos
import ru.hse.logs.engine.processLogs
import ru.hse.logs.model.ConfigurationException
import ru.hse.logs.model.LogAnalyzerException
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

private const val EXIT_FAILURE = 1
private const val EXIT_CONFIGURATION = 2
private const val EXIT_INTERRUPTED = 130

private val help = """
    Потоковый анализатор логов.
    Использование: <демонстрация> [--параметр значение]...

    Демонстрации:
${demos.joinToString("\n") { "      %-8s %s".format(it.name, it.description) }}

    Параметры (в скобках — переменная окружения и значение по умолчанию):
      --file PATH         входной файл (LOG_FILE, homework/examples/application.ndjson)
      --url URL           адрес HTTP-источника (LOG_URL, http://localhost:8080/logs)
      --reports-dir PATH  каталог файлов отчётов (REPORTS_DIR, homework/build/demo-reports)
""".trimIndent()

fun main(args: Array<String>) {
    if (args.isEmpty() || args.contentEquals(arrayOf("--help"))) return println(help)
    val (demo, settings) = try {
        parseArguments(args.toList())
    } catch (e: IllegalArgumentException) {
        System.err.println("${e.message}\nСписок параметров: --help")
        exitProcess(EXIT_CONFIGURATION)
    }
    val exitCode = run(demo, settings)
    if (exitCode != 0) exitProcess(exitCode)
}

internal fun parseArguments(
    args: List<String>,
    environment: Map<String, String> = System.getenv(),
): Pair<Demo, DemoSettings> {
    val demo = requireNotNull(demos.find { it.name == args.first() }) { "Неизвестная демонстрация: ${args.first()}" }
    val options = args.drop(1)
    require(options.size % 2 == 0) { "Ожидаются пары --параметр значение" }
    val values = mutableMapOf<String, String>()
    options.chunked(2).forEach { (key, value) ->
        require(key in setOf("--file", "--url", "--reports-dir")) { "Неизвестный параметр: $key" }
        require(values.put(key, value) == null) { "Параметр указан повторно: $key" }
    }
    fun setting(option: String, variable: String, default: String) = values[option] ?: environment[variable] ?: default
    return demo to DemoSettings(
        logFile = setting("--file", "LOG_FILE", "homework/examples/application.ndjson"),
        logUrl = setting("--url", "LOG_URL", "http://localhost:8080/logs"),
        reportsDir = setting("--reports-dir", "REPORTS_DIR", "homework/build/demo-reports"),
    )
}

private fun run(demo: Demo, settings: DemoSettings): Int = try {
    runBlocking(Dispatchers.Default) {
        cancelOnShutdown { processLogs(demo.sources(settings), demo.analyzers(), demo.reports(settings)) }
    }
    0
} catch (_: CancellationException) {
    EXIT_INTERRUPTED
} catch (e: ConfigurationException) {
    System.err.println(e.message)
    EXIT_CONFIGURATION
} catch (e: LogAnalyzerException) {
    System.err.println("Ошибка. ${e.message}")
    e.cause?.let { System.err.println("Причина: $it") }
    EXIT_FAILURE
}

/** По Ctrl+C отменяет [block] и даёт ему время закрыть файлы и соединения. */
private suspend fun cancelOnShutdown(block: suspend () -> Unit) = coroutineScope {
    val finished = CompletableDeferred<Unit>()
    val scope = this
    val hook = thread(start = false, name = "shutdown") {
        scope.cancel()
        runBlocking { withTimeoutOrNull(5.seconds) { finished.await() } }
    }
    Runtime.getRuntime().addShutdownHook(hook)
    try {
        block()
    } finally {
        finished.complete(Unit)
        try {
            Runtime.getRuntime().removeShutdownHook(hook)
        } catch (_: IllegalStateException) {
            // JVM уже завершается: hook выполняется сейчас.
        }
    }
}
