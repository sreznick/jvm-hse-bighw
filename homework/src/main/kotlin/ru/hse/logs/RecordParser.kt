package ru.hse.logs

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class InvalidRecordException(message: String, cause: Throwable? = null) : Exception(message, cause)

fun parseRecord(text: String): Fields {
    val element = try {
        Json.parseToJsonElement(text)
    } catch (e: SerializationException) {
        throw InvalidRecordException("некорректный JSON", e)
    }
    return parseRecord(element)
}

fun parseRecord(element: JsonElement): Fields {
    if (element !is JsonObject) throw InvalidRecordException("ожидается JSON-объект")
    return Fields(element.mapValues { (name, value) -> parseField(name, value) })
}

private fun parseField(name: String, value: JsonElement): FieldValue = when {
    value is JsonNull -> FieldValue.Null
    value !is JsonPrimitive -> throw InvalidRecordException("поле '$name' содержит вложенный объект или массив")
    value.isString -> FieldValue.Text(value.content)
    value.content == "true" -> FieldValue.Logical(true)
    value.content == "false" -> FieldValue.Logical(false)
    JSON_NUMBER.matches(value.content) -> FieldValue.Number(value.content.toDouble())
    else -> throw InvalidRecordException("поле '$name' содержит недопустимое значение ${value.content}")
}

private val JSON_NUMBER = Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""")
