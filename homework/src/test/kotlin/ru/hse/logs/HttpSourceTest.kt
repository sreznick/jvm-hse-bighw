package ru.hse.logs

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import ru.hse.logs.dsl.InvalidPolicy
import ru.hse.logs.dsl.analyzers
import ru.hse.logs.dsl.sources
import ru.hse.logs.model.SourceException
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class HttpSourceTest {
    private val echo = analyzers {
        analyzer("echo") { on("all") action { print(R["id"]) } }
    }

    private fun http(
        address: String,
        repeats: Int = 0,
        limit: Int = 10_000,
        policy: InvalidPolicy = InvalidPolicy.FAIL,
        requestTimeout: Duration = 5.seconds,
        pause: Duration = 10.milliseconds,
    ) = sources {
        http("web") {
            url = address
            poll = pause
            timeout = requestTimeout
            retry { attempts = repeats; delay = pause }
            maxResponseBytes = limit
            invalid = policy
        }
    }

    private fun page(records: String, next: String? = null) = Reply(
        200, """{"records":[$records],"nextCursor":${next?.let { "\"$it\"" }},"done":${next == null}}""",
    )

    @Test fun `pages come in order and cursors are encoded`() = test {
        val cursor = "страница 1 /+?=&%#"
        val pages = listOf(page("""{"id":"a"},{"id":"b"}""", cursor), page("", "x"), page("""{"id":"c"}"""))
        FakeServer { pages[it] }.use { server ->
            assertEquals(listOf("echo\ta", "echo\tb", "echo\tc"), execute(http(server.url), echo).lines)
            assertEquals(listOf(null, cursor, "x"), server.cursors.toList())
        }
    }

    @Test fun `query of the configured address is kept`() = test {
        FakeServer { page("") }.use { server ->
            execute(http(server.url + "?tenant=1"), echo)
            assertEquals("tenant=1", server.cursors.single())
        }
    }

    @Test fun `temporary failures repeat the same request and the counter resets`() = test {
        val replies = listOf(
            Reply(503, ""), Reply(429, ""), page("""{"id":"a"}""", "next"),
            Reply(500, ""), Reply(599, ""), page("""{"id":"b"}"""),
        )
        FakeServer { replies[it] }.use { server ->
            assertEquals(listOf("echo\ta", "echo\tb"), execute(http(server.url, repeats = 2), echo).lines)
            assertEquals(listOf(null, null, null, "next", "next", "next"), server.cursors.toList())
        }
    }

    @Test fun `exhausted retries stop the program`() = test {
        for (repeats in listOf(0, 2)) FakeServer { Reply(503, "") }.use { server ->
            val error = assertFailsWith<SourceException> { execute(http(server.url, repeats = repeats), echo) }
            assertContains(error.message!!, "503")
            assertEquals(repeats + 1, server.cursors.size)
        }
    }

    @Test fun `timeout is retried`() = test {
        FakeServer { page("""{"id":"a"}""").let { r -> if (it == 0) Reply(200, r.body, 2_000) else r } }.use { server ->
            val source = http(server.url, repeats = 1, requestTimeout = 300.milliseconds)
            assertEquals(listOf("echo\ta"), execute(source, echo).lines)
        }
    }

    @Test fun `timeout covers the response body`() = test {
        // Заголовки приходят сразу, а тело — никогда.
        ServerSocket(0).use { socket ->
            val server = Thread {
                runCatching {
                    socket.accept().use {
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n{".toByteArray())
                        Thread.sleep(10_000)
                    }
                }
            }.apply { isDaemon = true; start() }
            val source = http("http://127.0.0.1:${socket.localPort}/", requestTimeout = 300.milliseconds)
            assertContains(assertFailsWith<SourceException> { execute(source, echo) }.message!!, "тайм-аут")
            server.interrupt()
        }
    }

    @Test fun `network error is reported after retries`() = test {
        val port = ServerSocket(0).use { it.localPort }
        val captured = Captured()
        assertFailsWith<SourceException> { execute(http("http://127.0.0.1:$port/", repeats = 1), echo, captured = captured) }
        assertContains(captured.diagnostics, "повтор 1 из 1")
    }

    @Test fun `bad status, structure and size are not retried even with SKIP`() = test {
        val replies = listOf(
            Reply(404, ""), Reply(302, ""),
            Reply(200, "oops"), Reply(200, "[]"),
            Reply(200, """{"records":{},"nextCursor":null,"done":true}"""),
            Reply(200, """{"records":[{"id":"a"}],"nextCursor":"x","done":"false"}"""),
            Reply(200, """{"records":[{"id":"a"}],"nextCursor":null,"done":false}"""),
            Reply(200, """{"records":[{"id":"a"}],"nextCursor":5,"done":true}"""),
            page("""{"id":"${"x".repeat(1_000)}"}"""),
        )
        for (reply in replies) FakeServer { reply }.use { server ->
            val captured = Captured()
            val source = http(server.url, repeats = 3, limit = 500, policy = InvalidPolicy.SKIP)
            assertFailsWith<SourceException>(reply.body) { execute(source, echo, captured = captured) }
            assertEquals(1, server.cursors.size)
            assertEquals(emptyList(), captured.lines)
        }
    }

    @Test fun `response of exactly maxResponseBytes is accepted`() = test {
        val reply = page("""{"id":"a"}""")
        FakeServer { reply }.use { server ->
            assertEquals(listOf("echo\ta"), execute(http(server.url, limit = reply.body.length), echo).lines)
        }
        FakeServer { reply }.use { server ->
            assertFailsWith<SourceException> { execute(http(server.url, limit = reply.body.length - 1), echo) }
        }
    }

    @Test fun `invalid records follow the policy`() = test {
        FakeServer { page("""{"id":"a"},"text",{"id":[]},{"id":"b"}""") }.use { server ->
            val result = execute(http(server.url, policy = InvalidPolicy.SKIP), echo)
            assertEquals(listOf("echo\ta", "echo\tb"), result.lines)
            assertContains(result.diagnostics, "запись 3")
            assertFailsWith<SourceException> { execute(http(server.url), echo) }
        }
    }

    @Test fun `next page is requested only after the current one is processed`() = test {
        val processed = AtomicInteger()
        val seen = mutableListOf<Int>()
        val slow = analyzers {
            analyzer("slow") { on("all") action { Thread.sleep(50); processed.incrementAndGet() } }
        }
        FakeServer { index ->
            seen += processed.get()
            page("{},{},{}", if (index < 2) "$index" else null)
        }.use { server -> execute(http(server.url), slow) }
        assertEquals(listOf(0, 3, 6), seen)
    }

    @Test fun `cancellation interrupts request, poll and retry waits`() = test {
        val replies = listOf(Reply(200, "", 60_000), page("", "x"), Reply(503, ""))
        for (reply in replies) FakeServer { reply }.use { server ->
            coroutineScope {
                val source = http(server.url, repeats = 5, requestTimeout = 5.minutes, pause = 5.minutes)
                val job = launch { execute(source, echo) }
                eventually { server.cursors.isNotEmpty() }
                job.cancelAndJoin()
            }
            assertEquals(1, server.cursors.size)
        }
    }
}
