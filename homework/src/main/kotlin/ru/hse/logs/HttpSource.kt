package ru.hse.logs

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private class Page(val records: List<JsonElement>, val nextCursor: String?, val done: Boolean)

private sealed interface Attempt {
    class Success(val body: String) : Attempt

    class Retryable(val reason: String, val cause: Exception? = null) : Attempt
}

class HttpSource(private val config: HttpSourceConfig, private val warn: suspend (String) -> Unit) {
    private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

    suspend fun readRecords(onRecord: suspend (number: Long, record: JsonElement) -> Unit) {
        try {
            var cursor: String? = null
            var number = 0L
            while (true) {
                val page = parsePage(loadWithRetries(cursor))
                for (record in page.records) onRecord(++number, record)
                if (page.done) return
                cursor = page.nextCursor
                delay(config.poll)
            }
        } finally {
            client.shutdownNow()
        }
    }

    private suspend fun loadWithRetries(cursor: String?): String {
        var retries = 0
        while (true) {
            when (val attempt = load(cursor)) {
                is Attempt.Success -> return attempt.body
                is Attempt.Retryable -> {
                    if (retries == config.retryAttempts) {
                        fail("${attempt.reason}, повторов сделано: $retries", attempt.cause)
                    }
                    retries++
                    warn("${attempt.reason}, повтор $retries из ${config.retryAttempts} через ${config.retryDelay}")
                    delay(config.retryDelay)
                }
            }
        }
    }

    private suspend fun load(cursor: String?): Attempt = try {
        withTimeoutOrNull(config.timeout) {
            runInterruptible(Dispatchers.IO) { request(cursor) }
        } ?: Attempt.Retryable("нет ответа за ${config.timeout}")
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        Attempt.Retryable("сетевая ошибка: ${e.message ?: e}", e)
    }

    private fun request(cursor: String?): Attempt {
        val request = HttpRequest.newBuilder(pageUri(cursor)).GET().build()
        val response = client.send(request, BodyHandlers.ofInputStream())
        response.body().use { body ->
            val status = response.statusCode()
            return when {
                status == 200 -> Attempt.Success(readLimited(body))
                status == 429 || status in 500..599 -> Attempt.Retryable("код ответа $status")
                else -> fail("код ответа $status")
            }
        }
    }

    private fun pageUri(cursor: String?): URI {
        if (cursor == null) return URI.create(config.url)
        val separator = if ('?' in config.url) '&' else '?'
        return URI.create(config.url + separator + "cursor=" + URLEncoder.encode(cursor, Charsets.UTF_8))
    }

    private fun readLimited(body: InputStream): String {
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = body.read(buffer)
            if (count == -1) return result.toString(Charsets.UTF_8)
            if (count > config.maxResponseBytes - result.size()) {
                fail("ответ больше maxResponseBytes = ${config.maxResponseBytes}")
            }
            result.write(buffer, 0, count)
        }
    }

    private fun parsePage(body: String): Page {
        val root = try {
            Json.parseToJsonElement(body)
        } catch (e: SerializationException) {
            fail("ответ не является корректным JSON", e)
        }
        if (root !is JsonObject) fail("ответ должен быть JSON-объектом")

        val records = root["records"] as? JsonArray ?: fail("поле records должно быть массивом")
        val done = (root["done"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            ?: fail("поле done должно быть логическим значением")
        val nextCursor = when (val value = root["nextCursor"]) {
            null, JsonNull -> null
            is JsonPrimitive -> if (value.isString) value.content else fail("поле nextCursor должно быть строкой")
            else -> fail("поле nextCursor должно быть строкой")
        }
        if (!done && nextCursor == null) fail("при done = false нужна строка nextCursor")
        return Page(records, nextCursor, done)
    }

    private fun fail(reason: String, cause: Exception? = null): Nothing =
        throw ProcessingException("Источник '${config.name}': $reason", cause)
}
