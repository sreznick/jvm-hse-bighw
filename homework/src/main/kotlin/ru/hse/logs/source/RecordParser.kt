package ru.hse.logs.source

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ru.hse.logs.model.FieldValue
import java.nio.charset.CharacterCodingException

/** Данные не соответствуют формату. Решение о дальнейшей судьбе записи принимает источник. */
internal class InvalidDataException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal fun parseJson(bytes: ByteArray): JsonElement = try {
    Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true))
} catch (e: SerializationException) {
    // Со второй строки сообщения библиотека повторяет сами входные данные: в диагностике они не нужны.
    throw InvalidDataException("некорректный JSON: ${e.message?.lineSequence()?.first()}", e)
} catch (e: CharacterCodingException) {
    throw InvalidDataException("некорректная кодировка, ожидается UTF-8", e)
}

internal fun parseFields(element: JsonElement): Map<String, FieldValue> {
    if (element !is JsonObject) throw InvalidDataException("запись должна быть JSON-объектом")
    return element.mapValues { (name, value) ->
        when (value) {
            is JsonObject, is JsonArray ->
                throw InvalidDataException("поле '$name': вложенные объекты и массивы не поддерживаются")
            is JsonPrimitive -> parseValue(name, value)
        }
    }
}

private val JSON_NUMBER = Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""")

/** Библиотека принимает любые слова без кавычек (`abc`, `NaN`, `01`), поэтому литералы проверяем сами. */
private fun parseValue(name: String, value: JsonPrimitive): FieldValue {
    val content = value.content
    return when {
        value is JsonNull -> FieldValue.Null
        value.isString -> FieldValue.Text(content)
        content == "true" -> FieldValue.Logical(true)
        content == "false" -> FieldValue.Logical(false)
        JSON_NUMBER.matches(content) -> {
            val number = content.toDouble()
            if (number.isInfinite()) throw InvalidDataException("поле '$name': число $content не помещается в Double")
            FieldValue.Number(number)
        }
        else -> throw InvalidDataException("поле '$name': недопустимое значение $content")
    }
}
