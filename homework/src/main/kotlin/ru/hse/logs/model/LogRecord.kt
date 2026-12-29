package ru.hse.logs.model

/**
 * Неизменяемая запись лога. Сведения о происхождении хранятся отдельно от полей,
 * поэтому поле JSON с именем `source` или `number` с ними не конфликтует.
 *
 * @property source имя источника
 * @property number порядковый номер записи в источнике, начиная с 1 (пропущенные записи тоже нумеруются)
 * @property line номер строки; только для файлов
 */
class LogRecord(
    val source: String,
    val number: Long,
    val line: Long?,
    fields: Map<String, FieldValue>,
) {
    private val fields: Map<String, FieldValue> = fields.toMap()

    operator fun get(name: String): FieldValue = fields[name] ?: FieldValue.Null

    fun string(name: String): String = stringOrNull(name) ?: missing(name, "String")
    fun number(name: String): Double = numberOrNull(name) ?: missing(name, "Number")
    fun boolean(name: String): Boolean = booleanOrNull(name) ?: missing(name, "Boolean")

    fun stringOrNull(name: String): String? = when (val value = get(name)) {
        is FieldValue.Text -> value.value
        FieldValue.Null -> null
        else -> throw FieldAccessException(name, "String", value.typeName)
    }

    fun numberOrNull(name: String): Double? = when (val value = get(name)) {
        is FieldValue.Number -> value.value
        FieldValue.Null -> null
        else -> throw FieldAccessException(name, "Number", value.typeName)
    }

    fun booleanOrNull(name: String): Boolean? = when (val value = get(name)) {
        is FieldValue.Logical -> value.value
        FieldValue.Null -> null
        else -> throw FieldAccessException(name, "Boolean", value.typeName)
    }

    private fun missing(name: String, expected: String): Nothing =
        throw FieldAccessException(name, expected, FieldValue.Null.typeName)

    override fun toString(): String =
        "источник '$source', запись $number" + (line?.let { ", строка $it" } ?: "")
}

private val FieldValue.typeName: String
    get() = when (this) {
        is FieldValue.Text -> "String"
        is FieldValue.Number -> "Number"
        is FieldValue.Logical -> "Boolean"
        FieldValue.Null -> "null (поля нет или его значение null)"
    }

class FieldAccessException(val field: String, val expected: String, val actual: String) :
    RuntimeException("Поле '$field': ожидался тип $expected, фактический тип: $actual")
