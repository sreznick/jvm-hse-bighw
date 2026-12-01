package ru.hse.logserver

import kotlinx.serialization.json.*
import java.nio.file.Files

internal class Pages(options: Options) {
    private val responses: List<ByteArray>
    private val cursorIndexes: Map<String, Int>

    init {
        val lines = options.input?.let { Files.readAllLines(it) }
            ?: requireNotNull(Pages::class.java.getResourceAsStream("/logs.ndjson")) {
                "Не найден встроенный logs.ndjson"
            }.bufferedReader(Charsets.UTF_8).use { it.readLines() }
        val records = lines.mapIndexed { index, line ->
            val record = try { Json.parseToJsonElement(line) }
            catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("Строка ${index + 1}: неверный JSON", e)
            }
            require(record is JsonObject && record.values.all { it is JsonPrimitive }) {
                "Строка ${index + 1}: нужен JSON-объект со скалярными значениями"
            }
            record
        }
        val chunks: MutableList<List<JsonElement>> = records.chunked(options.pageSize).toMutableList()
        if (chunks.isEmpty()) chunks.add(emptyList())
        when (options.scenario) {
            Scenario.EMPTY -> {
                val withEmpty = chunks.flatMap { listOf(emptyList(), it) }
                chunks.clear(); chunks.addAll(withEmpty)
            }
            Scenario.INVALID_RECORD -> chunks[0] = chunks[0] + JsonPrimitive("not a log record")
            Scenario.OVERSIZED -> chunks[0] = chunks[0] + buildJsonObject {
                put("message", "x".repeat(options.payloadBytes))
            }
            Scenario.ENDLESS -> chunks.add(emptyList())
            else -> Unit
        }
        // Intentionally include spaces, Unicode and query metacharacters.
        // Clients MUST treat cursors as opaque strings and encode query parameters.
        val cursors = chunks.indices.map { "страница $it /+?=&" }
        cursorIndexes = cursors.withIndex().associate { it.value to it.index }
        responses = chunks.mapIndexed { index, chunk ->
            val last = index == chunks.lastIndex
            val done = last && options.scenario != Scenario.ENDLESS
            buildJsonObject {
                put("records", JsonArray(chunk))
                put("nextCursor", when {
                    done -> JsonNull
                    last -> JsonPrimitive(cursors[index]) // endless empty tail is stable
                    else -> JsonPrimitive(cursors[index + 1])
                })
                if (options.scenario == Scenario.INVALID_ENVELOPE) put("done", "not a boolean")
                else put("done", done)
            }.toString().toByteArray(Charsets.UTF_8)
        }
    }

    fun index(cursor: String?): Int? = if (cursor == null) 0 else cursorIndexes[cursor]
    fun response(index: Int): ByteArray = responses[index]
}
