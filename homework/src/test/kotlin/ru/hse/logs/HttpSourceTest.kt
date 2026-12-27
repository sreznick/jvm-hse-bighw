package ru.hse.logs

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class HttpSourceTest {
    private class Reply(val status: Int, val body: String, val delayMs: Long = 0)

    private val out = ByteArrayOutputStream()
    private val err = ByteArrayOutputStream()

    private val cursors: MutableList<String?> = Collections.synchronizedList(mutableListOf())
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)

    @AfterTest
    fun stopServer() {
        server.stop(0)
        executor.shutdownNow()
    }

    @Test
    fun `reads pages in order and encodes the cursor`() {
        val cursor = "страница 1 /+?=&%"
        replies(
            Reply(200, """{"records":[{"n":1},{"n":2}],"nextCursor":"$cursor","done":false}"""),
            Reply(200, """{"records":[],"nextCursor":"empty","done":false}"""),
            Reply(200, """{"records":[{"n":3}],"nextCursor":null,"done":true}"""),
        )

        run()

        assertEquals(listOf("a\t1.0", "a\t2.0", "a\t3.0"), out.lines())
        assertEquals(listOf(null, cursor, "empty"), cursors)
    }

    @Test
    fun `retries the same page and resets the counter after success`() {
        replies(
            Reply(503, ""), Reply(429, ""),
            Reply(200, """{"records":[{"n":1}],"nextCursor":"next","done":false}"""),
            Reply(500, ""), Reply(500, ""),
            Reply(200, """{"records":[{"n":2}],"done":true}"""),
        )

        run(attempts = 2)

        assertEquals(listOf("a\t1.0", "a\t2.0"), out.lines())
        assertEquals(listOf(null, null, null, "next", "next", "next"), cursors)
    }

    @Test
    fun `fails when retries are exhausted`() {
        replies(Reply(503, ""))
        assertContains(runAndFail(attempts = 2), "503")
        assertEquals(3, cursors.size)
    }

    @Test
    fun `zero attempts forbid retries`() {
        replies(Reply(503, ""))
        runAndFail(attempts = 0)
        assertEquals(1, cursors.size)
    }

    @Test
    fun `timeout is retried`() {
        replies(Reply(200, LAST_PAGE, delayMs = 5000), Reply(200, LAST_PAGE))
        run(attempts = 1)
        assertEquals(listOf("a\t1.0"), out.lines())
        assertEquals(2, cursors.size)
    }

    @Test
    fun `other statuses and broken pages fail without retries`() {
        val broken = listOf(
            Reply(404, ""),
            Reply(302, ""),
            Reply(200, "oops"),
            Reply(200, "[]"),
            Reply(200, """{"done":true}"""),
            Reply(200, """{"records":[],"done":"true"}"""),
            Reply(200, """{"records":[],"nextCursor":null,"done":false}"""),
            Reply(200, """{"records":[],"nextCursor":5,"done":false}"""),
            Reply(200, """{"records":[{"text":"${"x".repeat(2000)}"}],"done":true}"""),
        )
        replies(*broken.toTypedArray())
        for (count in 1..broken.size) {
            assertContains(runAndFail(attempts = 3, policy = InvalidPolicy.SKIP), "'server'")
            assertEquals(count, cursors.size)
        }
        assertEquals(emptyList(), out.lines())
    }

    @Test
    fun `invalid record follows the policy`() {
        val page = Reply(200, """{"records":["oops",{"n":1}],"done":true}""")
        replies(page, page)

        run(policy = InvalidPolicy.SKIP)
        assertEquals(listOf("a\t1.0"), out.lines())
        assertContains(err.lines().single(), "запись 1")

        assertContains(runAndFail(policy = InvalidPolicy.FAIL), "запись 1")
    }

    @Test
    fun `cancellation interrupts a pending request`() = runBlocking {
        replies(Reply(200, LAST_PAGE, delayMs = 60_000))
        val job = launch(Dispatchers.Default) { runPipeline(pipeline(timeout = 1.minutes), PrintStream(out), PrintStream(err)) }
        withTimeout(10.seconds) {
            while (cursors.isEmpty()) delay(10)
            job.cancelAndJoin()
        }
    }

    private fun replies(vararg replies: Reply) {
        var next = 0
        server.executor = executor
        server.createContext("/logs") { exchange ->
            exchange.use {
                val reply = synchronized(replies) { replies[minOf(next++, replies.size - 1)] }
                cursors += exchange.requestURI.rawQuery?.let { URLDecoder.decode(it.removePrefix("cursor="), "UTF-8") }
                Thread.sleep(reply.delayMs)
                val bytes = reply.body.toByteArray()
                exchange.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
    }

    private fun pipeline(attempts: Int = 0, policy: InvalidPolicy = InvalidPolicy.FAIL, timeout: kotlin.time.Duration = 1.seconds) =
        Pipeline(
            sources {
                http("server") {
                    url = "http://127.0.0.1:${server.address.port}/logs"
                    poll = 10.milliseconds
                    this.timeout = timeout
                    retry {
                        this.attempts = attempts
                        delay = 10.milliseconds
                    }
                    maxResponseBytes = 1000
                    invalid = policy
                }
            },
            analyzers { analyzer("a") { on("all") action { print(R["n"]) } } },
        )

    private fun run(attempts: Int = 0, policy: InvalidPolicy = InvalidPolicy.FAIL) = runBlocking {
        withTimeout(20.seconds) { runPipeline(pipeline(attempts, policy), PrintStream(out), PrintStream(err)) }
    }

    private fun runAndFail(attempts: Int = 0, policy: InvalidPolicy = InvalidPolicy.FAIL): String =
        assertFailsWith<ProcessingException> { run(attempts, policy) }.message!!

    private fun ByteArrayOutputStream.lines(): List<String> = toString().lines().dropLast(1)

    private companion object {
        const val LAST_PAGE = """{"records":[{"n":1}],"done":true}"""
    }
}
