package ru.hse.logs

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import ru.hse.logs.dsl.AnalyzersDescription
import ru.hse.logs.dsl.ReportsDescription
import ru.hse.logs.dsl.SourcesDescription
import ru.hse.logs.dsl.reports
import ru.hse.logs.dsl.sources
import ru.hse.logs.engine.processLogs
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class Captured {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val lines: List<String> get() = out.toString(Charsets.UTF_8).lines().dropLast(1)
    val diagnostics: String get() = err.toString(Charsets.UTF_8)
}

fun test(block: suspend () -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(20.seconds) { block() } }

suspend fun execute(
    sources: SourcesDescription,
    analyzers: AnalyzersDescription,
    reports: ReportsDescription = reports { },
    captured: Captured = Captured(),
): Captured {
    processLogs(sources, analyzers, reports, captured.out, captured.err)
    return captured
}

suspend fun eventually(condition: () -> Boolean) {
    while (!condition()) delay(10.milliseconds)
}

fun Path.file(name: String, text: String): String = resolve(name).apply { writeText(text) }.toString()

fun once(file: String) = sources {
    file("app") {
        path = file
        mode = ONCE
        invalid = FAIL
    }
}

fun follow(file: String) = sources {
    file("app") {
        path = file
        mode = FOLLOW
        invalid = SKIP
    }
}

/** Записи вида {"id":1}, по одной на строку. */
fun ids(range: IntRange): String = range.joinToString("") { "{\"id\":$it}\n" }

class Reply(val status: Int, val body: String, val delayMillis: Long = 0)

/** Сервер, отвечающий по порядковому номеру запроса (с нуля). Запоминает курсоры. */
class FakeServer(private val reply: (Int) -> Reply) : AutoCloseable {
    val cursors = CopyOnWriteArrayList<String?>()
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url: String get() = "http://127.0.0.1:${server.address.port}/logs"

    init {
        server.executor = executor
        server.createContext("/logs") { exchange ->
            exchange.use {
                val index = synchronized(cursors) {
                    cursors += exchange.requestURI.rawQuery?.removePrefix("cursor=")
                        ?.let { URLDecoder.decode(it, Charsets.UTF_8) }
                    cursors.size - 1
                }
                val answer = reply(index)
                Thread.sleep(answer.delayMillis)
                val bytes = answer.body.toByteArray()
                exchange.sendResponseHeaders(answer.status, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}
