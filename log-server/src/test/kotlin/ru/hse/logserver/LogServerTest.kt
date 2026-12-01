package ru.hse.logserver

import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.file.Files
import java.time.Duration
import kotlin.test.*

class LogServerTest {
    private fun withServer(options: Options = Options(port = 0), block: (URI, HttpClient) -> Unit) {
        LogServer(options).use { server ->
            server.start()
            HttpClient.newHttpClient().use { client ->
                block(URI("http://127.0.0.1:${server.address.port}/logs"), client)
            }
        }
    }

    private fun HttpClient.get(uri: URI): HttpResponse<String> = send(
        HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build(),
        HttpResponse.BodyHandlers.ofString(),
    )
    private fun page(body: String): JsonObject = Json.parseToJsonElement(body).jsonObject
    private fun next(base: URI, page: JsonObject): URI = URI(
        "$base?cursor=${URLEncoder.encode(page.getValue("nextCursor").jsonPrimitive.content, Charsets.UTF_8)}"
    )

    @Test fun `pagination is stable and has no overlapping records`() = withServer { base, client ->
        var uri = base
        val ids = mutableListOf<Int>()
        var finished = false
        repeat(10) {
            if (!finished) {
                val first = client.get(uri)
                assertEquals(200, first.statusCode())
                assertEquals(first.body(), client.get(uri).body(), "same cursor must return the same page")
                assertEquals("application/json; charset=utf-8", first.headers().firstValue("Content-Type").orElseThrow())
                val p = page(first.body())
                ids += p.getValue("records").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.int }
                finished = p.getValue("done").jsonPrimitive.boolean
                if (!finished) {
                    assertContains(p.getValue("nextCursor").jsonPrimitive.content, "/+?=&")
                    uri = next(base, p)
                } else assertEquals(JsonNull, p["nextCursor"])
            }
        }
        assertTrue(finished)
        assertEquals((1..6).toList(), ids)
    }

    @Test fun `empty nonterminal page is stable and advances to records`() =
        withServer(Options(port = 0, scenario = Scenario.EMPTY)) { base, client ->
            val response = client.get(base)
            val empty = page(response.body())
            assertTrue(empty.getValue("records").jsonArray.isEmpty())
            assertFalse(empty.getValue("done").jsonPrimitive.boolean)
            assertEquals(response.body(), client.get(base).body())
            val populated = page(client.get(next(base, empty)).body())
            assertEquals(2, populated.getValue("records").jsonArray.size)
        }

    @Test fun `retry errors repeat for each page then successful response is stable`() {
        for (status in listOf(429, 503)) withServer(
            Options(port = 0, scenario = Scenario.RETRY, failures = 2, failureStatus = status)
        ) { base, client ->
            assertEquals(status, client.get(base).statusCode())
            assertEquals(status, client.get(base).statusCode())
            val accepted = client.get(base)
            assertEquals(200, accepted.statusCode())
            assertEquals(accepted.body(), client.get(base).body())
            val second = next(base, page(accepted.body()))
            assertEquals(status, client.get(second).statusCode())
            assertEquals(status, client.get(second).statusCode())
            assertEquals(200, client.get(second).statusCode())
        }
    }

    @Test fun `endless source finishes records and then repeats only empty pages`() =
        withServer(Options(port = 0, scenario = Scenario.ENDLESS)) { base, client ->
            var uri = base
            val ids = mutableListOf<Int>()
            repeat(5) {
                val p = page(client.get(uri).body())
                assertFalse(p.getValue("done").jsonPrimitive.boolean)
                ids += p.getValue("records").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.int }
                uri = next(base, p)
            }
            assertEquals((1..6).toList(), ids)
            val tail = client.get(uri)
            assertTrue(page(tail.body()).getValue("records").jsonArray.isEmpty())
            assertEquals(tail.body(), client.get(uri).body())
        }

    @Test fun `invalid record does not corrupt envelope`() =
        withServer(Options(port = 0, scenario = Scenario.INVALID_RECORD)) { base, client ->
            val p = page(client.get(base).body())
            assertIs<JsonPrimitive>(p.getValue("records").jsonArray.last())
            assertFalse(p.getValue("done").jsonPrimitive.boolean)
        }

    @Test fun `invalid envelope has an invalid done type`() =
        withServer(Options(port = 0, scenario = Scenario.INVALID_ENVELOPE)) { base, client ->
            val p = page(client.get(base).body())
            assertTrue(p.getValue("done").jsonPrimitive.isString)
            assertNull(p.getValue("done").jsonPrimitive.booleanOrNull)
        }

    @Test fun `oversized response is valid JSON and exceeds client limit`() =
        withServer(Options(port = 0, scenario = Scenario.OVERSIZED, payloadBytes = 1_048_577)) { base, client ->
            val response = client.get(base)
            assertEquals(200, response.statusCode())
            assertTrue(response.body().toByteArray(Charsets.UTF_8).size > 1_048_576)
            assertTrue(page(response.body()).getValue("records").jsonArray.isNotEmpty())
        }

    @Test fun `delayed response triggers a client timeout`() =
        withServer(Options(port = 0, scenario = Scenario.SLOW, delayMillis = 1500)) { base, client ->
            val request = HttpRequest.newBuilder(base).timeout(Duration.ofMillis(100)).GET().build()
            assertFailsWith<HttpTimeoutException> { client.send(request, HttpResponse.BodyHandlers.ofString()) }
        }

    @Test fun `paths methods and malformed cursor queries are rejected`() = withServer { base, client ->
        assertEquals(404, client.get(URI("$base/extra")).statusCode())
        val post = HttpRequest.newBuilder(base).POST(HttpRequest.BodyPublishers.noBody()).build()
        assertEquals(405, client.send(post, HttpResponse.BodyHandlers.ofString()).statusCode())
        for (query in listOf("cursor=unknown", "cursor=", "other=x", "cursor=x&cursor=y")) {
            assertEquals(400, client.get(URI("$base?$query")).statusCode(), query)
        }
        assertFailsWith<IllegalArgumentException> { parseCursor("cursor=%ZZ") }
    }

    @Test fun `input fixture is loaded once and an empty file ends immediately`() {
        val input = Files.createTempFile("http-logs-", ".ndjson")
        try {
            Files.writeString(input, """{"id":42,"message":"custom","optional":null}
""")
            withServer(Options(port = 0, input = input)) { base, client ->
                val original = client.get(base).body()
                Files.writeString(input, "")
                assertEquals(original, client.get(base).body())
                assertEquals(42, page(original).getValue("records").jsonArray.single().jsonObject["id"]!!.jsonPrimitive.int)
            }
            withServer(Options(port = 0, input = input)) { base, client ->
                val p = page(client.get(base).body())
                assertTrue(p.getValue("done").jsonPrimitive.boolean)
                assertTrue(p.getValue("records").jsonArray.isEmpty())
            }
            Files.writeString(input, "{\"nested\":{}}")
            assertFailsWith<IllegalArgumentException> { LogServer(Options(port = 0, input = input)) }
        } finally { Files.deleteIfExists(input) }
    }

    @Test fun `CLI validates options and does not silently ignore mistakes`() {
        assertEquals(Scenario.RETRY, parseOptions(arrayOf("--scenario", "retry")).scenario)
        assertEquals(0, parseOptions(arrayOf("--port", "0")).port)
        for (args in listOf(
            arrayOf("--port", "-1"), arrayOf("--page-size", "0"), arrayOf("--failures", "-1"),
            arrayOf("--failure-status", "200"), arrayOf("--delay-ms", "-1"), arrayOf("--scenario", "unknown"),
            arrayOf("--port", "8080", "--port", "8081"), arrayOf("--unknown", "x"), arrayOf("--port"),
        )) assertFailsWith<IllegalArgumentException>(args.joinToString(" ")) { parseOptions(args) }
    }
}
