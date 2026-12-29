package ru.hse.logs.output

import ru.hse.logs.model.FieldValue

/** Одна строка вывода: значения через табуляцию и перевод строки в конце. */
internal fun line(vararg values: Any?): String = line(values.asList())

internal fun line(values: List<Any?>): String =
    values.joinToString(separator = "\t", postfix = "\n", transform = ::display)

/** Переводы строк внутри значений экранируются, иначе одна логическая строка распалась бы на несколько. */
private fun display(value: Any?): String = when (value) {
    is FieldValue.Text -> value.value
    is FieldValue.Number -> value.value.toString()
    is FieldValue.Logical -> value.value.toString()
    FieldValue.Null -> "null"
    else -> value.toString()
}.replace("\r", "\\r").replace("\n", "\\n")
