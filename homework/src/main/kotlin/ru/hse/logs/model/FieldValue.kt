package ru.hse.logs.model

/** Значение поля записи. Отсутствующее поле и JSON `null` представлены одним вариантом [Null]. */
sealed interface FieldValue {
    data class Text(val value: String) : FieldValue
    data class Number(val value: Double) : FieldValue
    data class Logical(val value: Boolean) : FieldValue
    data object Null : FieldValue
}
