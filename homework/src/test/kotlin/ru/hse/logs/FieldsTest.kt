package ru.hse.logs

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

internal fun text(value: String) = FieldValue.Text(value)
internal fun number(value: Double) = FieldValue.Number(value)
internal fun fields(vararg values: Pair<String, FieldValue>) = Fields(mapOf(*values))

class FieldsTest {
    private val R = fields("service" to text("billing"), "duration" to number(1500.0), "message" to FieldValue.Null)

    @Test
    fun `reads existing values`() {
        assertEquals(text("billing"), R["service"])
        assertEquals("billing", R.string("service"))
        assertEquals(1500.0, R.number("duration"))
    }

    @Test
    fun `missing field and null look the same`() {
        assertEquals(FieldValue.Null, R["message"])
        assertEquals(FieldValue.Null, R["missing"])
        assertNull(R.stringOrNull("message"))
        assertNull(R.numberOrNull("missing"))
        assertFailsWith<FieldAccessException> { R.string("message") }
    }

    @Test
    fun `wrong type is an error even for OrNull`() {
        val error = assertFailsWith<FieldAccessException> { R.numberOrNull("service") }
        assertContains(error.message!!, "service")
        assertContains(error.message!!, "число")
        assertContains(error.message!!, "строка")
        assertFailsWith<FieldAccessException> { R.boolean("duration") }
    }
}
