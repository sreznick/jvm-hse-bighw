package ru.hse.logs

sealed interface FieldValue {
    data class Text(val value: String) : FieldValue
    data class Number(val value: Double) : FieldValue
    data class Logical(val value: Boolean) : FieldValue
    data object Null : FieldValue
}

class FieldAccessException(message: String) : Exception(message)

class Fields(private val values: Map<String, FieldValue>) {
    operator fun get(name: String): FieldValue = values[name] ?: FieldValue.Null

    fun stringOrNull(name: String): String? = when (val field = get(name)) {
        is FieldValue.Text -> field.value
        FieldValue.Null -> null
        else -> wrongType(name, "строка", field)
    }

    fun numberOrNull(name: String): Double? = when (val field = get(name)) {
        is FieldValue.Number -> field.value
        FieldValue.Null -> null
        else -> wrongType(name, "число", field)
    }

    fun booleanOrNull(name: String): Boolean? = when (val field = get(name)) {
        is FieldValue.Logical -> field.value
        FieldValue.Null -> null
        else -> wrongType(name, "логическое значение", field)
    }

    fun string(name: String): String = stringOrNull(name) ?: wrongType(name, "строка", FieldValue.Null)

    fun number(name: String): Double = numberOrNull(name) ?: wrongType(name, "число", FieldValue.Null)

    fun boolean(name: String): Boolean =
        booleanOrNull(name) ?: wrongType(name, "логическое значение", FieldValue.Null)

    private fun wrongType(name: String, expected: String, actual: FieldValue): Nothing {
        val actualType = when (actual) {
            is FieldValue.Text -> "строка"
            is FieldValue.Number -> "число"
            is FieldValue.Logical -> "логическое значение"
            FieldValue.Null -> "null или поле отсутствует"
        }
        throw FieldAccessException("Поле '$name': ожидается $expected, получено: $actualType")
    }
}

class LogRecord(
    val source: String,
    val number: Long,
    val line: Long?,
    val fields: Fields,
)
