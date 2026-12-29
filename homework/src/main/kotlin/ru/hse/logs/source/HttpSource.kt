package ru.hse.logs.source

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ru.hse.logs.engine.HttpSourceConfig
import ru.hse.logs.model.SourceException
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandler
import java.net.http.HttpResponse.BodySubscribers

/** Последовательно получает страницы: одновременно не более одного запроса и одной страницы в памяти. */
internal class HttpSource(
    private val config: HttpSourceConfig,
    private val client: HttpClient,
    private val emitter: RecordEmitter,
) {
    private class Page(val records: List<JsonElement>, val nextCursor: String?, val done: Boolean)

    private sealed interface Outcome {
        class Success(val body: ByteArray) : Outcome
        class Retryable(val problem: String, val cause: Throwable? = null) : Outcome
    }

    suspend fun run() {
        var cursor: String? = null
        while (true) {
            val (next, done) = loadPage(cursor)
            if (done) return
            cursor = next
            delay(config.poll)
        }
    }

    /**
     * Загружает страницу и ждёт её обработки всеми анализаторами. Страница остаётся локальной переменной
     * этой функции, поэтому к следующему запросу ни очереди, ни источник не удерживают её записи.
     */
    private suspend fun loadPage(cursor: String?): Pair<String?, Boolean> {
        val page = parsePage(fetch(cursor))
        page.records.forEach { record -> emitter.emit { record } }
        emitter.awaitProcessed()
        return page.nextCursor to page.done
    }

    /** Выполняет запрос с повторами. Счётчик повторов локальный, то есть сбрасывается после каждого успеха. */
    private suspend fun fetch(cursor: String?): ByteArray {
        var retries = 0
        while (true) {
            when (val outcome = request(cursor)) {
                is Outcome.Success -> return outcome.body
                is Outcome.Retryable -> {
                    if (retries == config.attempts) {
                        fail("${outcome.problem}; повторы исчерпаны (выполнено: $retries)", outcome.cause)
                    }
                    retries++
                    emitter.diagnose("${outcome.problem}; повтор $retries из ${config.attempts} через ${config.retryDelay}")
                    delay(config.retryDelay)
                }
            }
        }
    }

    private suspend fun request(cursor: String?): Outcome {
        val request = HttpRequest.newBuilder(pageUri(cursor)).GET().build()
        val response = try {
            // Ограничиваем весь обмен: HttpRequest.timeout не охватывает чтение тела.
            // Прерывание потока при тайм-ауте или отмене заставляет HttpClient закрыть запрос.
            withTimeoutOrNull(config.timeout) { runInterruptible { client.send(request, bodyHandler) } }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            return Outcome.Retryable("сетевая ошибка: $e", e)
        } ?: return Outcome.Retryable("тайм-аут запроса (${config.timeout})")

        return when (val status = response.statusCode()) {
            200 -> Outcome.Success(
                response.body() ?: fail("ответ превышает maxResponseBytes = ${config.maxResponseBytes}"),
            )
            429, in 500..599 -> Outcome.Retryable("HTTP-код $status")
            else -> fail("неожиданный HTTP-код $status")
        }
    }

    /** Тело ответа с ошибкой не нужно, поэтому не храним его. */
    private val bodyHandler = BodyHandler<ByteArray?> { info: HttpResponse.ResponseInfo ->
        if (info.statusCode() == 200) LimitedBody(config.maxResponseBytes) else BodySubscribers.replacing(null)
    }

    private fun pageUri(cursor: String?): URI {
        if (cursor == null) return config.url
        val separator = if (config.url.rawQuery == null) "?" else "&"
        return URI("${config.url}${separator}cursor=${URLEncoder.encode(cursor, Charsets.UTF_8)}")
    }

    /** Проверяет структуру страницы целиком; сами записи проверит [RecordEmitter] по политике источника. */
    private fun parsePage(body: ByteArray): Page {
        val root = try {
            parseJson(body)
        } catch (e: InvalidDataException) {
            fail("неверный ответ: ${e.message}", e)
        }
        if (root !is JsonObject) fail("неверный ответ: ожидался JSON-объект")
        val records = root["records"] as? JsonArray ?: fail("неверный ответ: records должен быть массивом")
        val done = (root["done"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
            ?: fail("неверный ответ: done должен быть логическим значением")
        val cursor = when (val value = root["nextCursor"]) {
            null, JsonNull -> null
            is JsonPrimitive -> value.takeIf { it.isString }?.content
                ?: fail("неверный ответ: nextCursor должен быть строкой")
            else -> fail("неверный ответ: nextCursor должен быть строкой")
        }
        if (!done && cursor == null) fail("неверный ответ: при done = false нужен строковый nextCursor")
        return Page(records, cursor, done)
    }

    private fun fail(problem: String, cause: Throwable? = null): Nothing =
        throw SourceException(config.name, problem, cause)
}
