package ru.hse.logserver

import java.util.concurrent.CountDownLatch
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--help"))) {
        println("""
            HTTP-сервер логов. GET /logs, затем GET /logs?cursor=<закодированный nextCursor>.
            --host ADDRESS       адрес привязки (127.0.0.1)
            --port N             порт (8080; 0 — выбрать свободный)
            --page-size N        записей на страницу (2)
            --input PATH         файл JSON Lines вместо встроенных 6 записей
            --scenario NAME      demo|retry|empty|slow|invalid-record|invalid-envelope|oversized|endless
            --failures N         неуспешных запросов на страницу в retry (2)
            --failure-status N   HTTP-код в retry: 429 или 5xx (503)
            --delay-ms N         задержка ответа в slow (1500)
            --payload-bytes N    длина ASCII-поля в oversized (2097152, максимум 16777216)
        """.trimIndent())
        return
    }
    val server = try { LogServer(parseOptions(args)) }
    catch (e: Exception) {
        System.err.println("Не удалось запустить сервер: ${e.message}")
        exitProcess(2)
    }
    val stopped = CountDownLatch(1)
    val hook = Thread({ try { server.close() } finally { stopped.countDown() } }, "log-server-shutdown")
    Runtime.getRuntime().addShutdownHook(hook)
    try {
        server.start()
        println("Log server: http://${server.address.hostString}:${server.address.port}/logs")
        println("Ctrl+C — остановить сервер. Счётчики повторов сбрасываются при перезапуске.")
        stopped.await()
    } finally { server.close() }
}
