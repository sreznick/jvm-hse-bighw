package ru.hse.logs

import ru.hse.logs.model.FieldAccessException
import ru.hse.logs.model.FieldValue
import ru.hse.logs.model.LogRecord
import ru.hse.logs.source.InvalidDataException
import ru.hse.logs.source.parseFields
import ru.hse.logs.source.parseJson
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RecordTest {
    private fun record(json: String) = LogRecord("s", 1, null, parseFields(parseJson(json.toByteArray())))

    @Test fun `typed access follows the table`() {
        val r = record("""{"service":"billing","duration":1500,"message":null,"ok":true,"text":"1500"}""")
        assertEquals(FieldValue.Text("billing"), r["service"])
        assertEquals(FieldValue.Number(1500.0), r["duration"])
        assertEquals(FieldValue.Logical(true), r["ok"])
        assertEquals(FieldValue.Null, r["message"])
        assertEquals(FieldValue.Null, r["missing"])
        assertEquals("billing", r.string("service"))
        assertEquals(1500.0, r.number("duration"))
        assertEquals(true, r.boolean("ok"))
        assertNull(r.stringOrNull("message"))
        assertNull(r.numberOrNull("missing"))
        assertNull(r.booleanOrNull("missing"))
        assertFailsWith<FieldAccessException> { r.string("message") }
        assertFailsWith<FieldAccessException> { r.boolean("missing") }
        assertFailsWith<FieldAccessException> { r.numberOrNull("text") }
        val error = assertFailsWith<FieldAccessException> { r.numberOrNull("service") }
        assertEquals(listOf("service", "Number", "String"), listOf(error.field, error.expected, error.actual))
        assertContains(error.message!!, "service")
    }

    @Test fun `invalid JSON records are rejected`() {
        val invalid = listOf(
            "", " ", "abc", "[]", "1", "{", "{} {}", """{"a":[]}""", """{"a":{}}""", """{"a":abc}""",
            """{"a":NaN}""", """{"a":01}""", """{"a":TRUE}""", """{"a":1,}""", """{"a":1e999}""",
        )
        for (json in invalid) assertFailsWith<InvalidDataException>(json) { record(json) }
        assertFailsWith<InvalidDataException> { parseJson(byteArrayOf('"'.code.toByte(), -1, '"'.code.toByte())) }
    }

    @Test fun `valid numbers are accepted`() {
        for (number in listOf("0", "-0.5", "1e3", "12.25E-2")) {
            assertEquals(number.toDouble(), record("""{"a":$number}""").number("a"))
        }
    }
}
