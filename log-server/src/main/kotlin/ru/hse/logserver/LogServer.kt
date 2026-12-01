package ru.hse.logserver

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class LogServer(private val options: Options) : Closeable {
    // Load and validate fixtures BEFORE binding the port.
    private val pages = Pages(options)
    private val attempts = ConcurrentHashMap<Int, AtomicInteger>()
    private val executor = Executors.newFixedThreadPool(4)
    private val server = HttpServer.create()
    private val closed = AtomicBoolean()
    val address: InetSocketAddress get() = server.address

    init {
        try {
            server.bind(InetSocketAddress(options.host, options.port), 0)
            server.executor = executor
            server.createContext("/logs", ::handle)
        } catch (e: Exception) {
            server.stop(0)
            executor.shutdownNow()
            throw e
        }
    }

    fun start() { server.start() }

    private fun handle(exchange: HttpExchange) {
        exchange.use {
            try {
                if (exchange.requestURI.rawPath != "/logs") {
                    errorResponse(exchange, 404, "Unknown path"); return
                }
                if (exchange.requestMethod != "GET") {
                    exchange.responseHeaders.set("Allow", "GET")
                    errorResponse(exchange, 405, "Use GET"); return
                }
                val cursor = try { parseCursor(exchange.requestURI.rawQuery) }
                catch (e: IllegalArgumentException) {
                    errorResponse(exchange, 400, e.message ?: "Invalid query"); return
                }
                val index = pages.index(cursor)
                if (index == null) {
                    errorResponse(exchange, 400, "Unknown cursor"); return
                }
                if (options.scenario == Scenario.SLOW) Thread.sleep(options.delayMillis)
                if (options.scenario == Scenario.RETRY &&
                    attempts.computeIfAbsent(index) { AtomicInteger() }.incrementAndGet() <= options.failures
                ) {
                    errorResponse(exchange, options.failureStatus, "Temporary failure; retry the same cursor")
                    return
                }
                respond(exchange, 200, pages.response(index))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: IOException) {
                // A timed-out/cancelled client may close while a response is being written.
            }
        }
    }

    private fun errorResponse(exchange: HttpExchange, status: Int, message: String) {
        respond(exchange, status, buildJsonObject { put("error", message) }.toString().toByteArray(UTF_8))
    }

    private fun respond(exchange: HttpExchange, status: Int, bytes: ByteArray) {
        exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        exchange.responseHeaders.set("Cache-Control", "no-store")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            server.stop(0)
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
    }
}

internal fun parseCursor(rawQuery: String?): String? {
    if (rawQuery == null) return null
    val parameters = rawQuery.split('&')
    require(parameters.size == 1) { "Use exactly one cursor parameter" }
    val pair = parameters.single().split('=', limit = 2)
    require(pair.size == 2 && URLDecoder.decode(pair[0], UTF_8) == "cursor") { "Expected cursor parameter" }
    return URLDecoder.decode(pair[1], UTF_8)
}
