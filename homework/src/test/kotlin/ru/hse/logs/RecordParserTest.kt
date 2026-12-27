package ru.hse.logs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RecordParserTest {
    @Test
    fun `parses all supported types`() {
        val record = parseRecord("""{"text":"1500","number":1500,"fraction":-1.5e2,"flag":true,"empty":null}""")

        assertEquals(FieldValue.Text("1500"), record["text"])
        assertEquals(FieldValue.Number(1500.0), record["number"])
        assertEquals(FieldValue.Number(-150.0), record["fraction"])
        assertEquals(FieldValue.Logical(true), record["flag"])
        assertEquals(FieldValue.Null, record["empty"])
    }

    @Test
    fun `rejects everything that is not a flat JSON object`() {
        val invalid = listOf(
            "", "   ", "oops", "[1]", "42", "null", "{", "{} {}",
            """{"a":{}}""", """{"a":[1]}""", """{"a":abc}""", """{"a":01}""", """{"a":NaN}""",
        )
        for (text in invalid) {
            assertFailsWith<InvalidRecordException>("Должно быть отклонено: '$text'") { parseRecord(text) }
        }
    }
}
