package ru.hse.logs

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.io.TempDir
import ru.hse.logs.dsl.analyzers
import ru.hse.logs.dsl.sources
import ru.hse.logs.model.SourceException
import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds

class FileSourceTest {
    @TempDir lateinit var dir: Path

    private val echo = analyzers {
        analyzer("echo") {
            on("all") action { print(R.number, R.line, R["text"]) }
            END { print("end") }
        }
    }

    @Test fun `CRLF, long unicode lines and no trailing newline`() = test {
        val long = "Привет🙂".repeat(20_000) // длиннее буфера чтения; символы попадают на границы порций
        val input = dir.file("in", "{\"text\":\"a\"}\r\n{\"text\":\"$long\"}\n{\"text\":\"b\"}")
        assertEquals(
            listOf("echo\t1\t1\ta", "echo\t2\t2\t$long", "echo\t3\t3\tb", "echo\tend"),
            execute(once(input), echo).lines,
        )
    }

    @Test fun `SKIP reports invalid lines and FAIL stops`() = test {
        val file = dir.file("in", "{\"text\":\"a\"}\n\nnot json\n{\"text\":\"b\"}\n")
        val skipping = sources { file("app") { path = file; mode = ONCE; invalid = SKIP } }
        val result = execute(skipping, echo)
        assertEquals(listOf("echo\t1\t1\ta", "echo\t4\t4\tb", "echo\tend"), result.lines)
        assertEquals(2, result.diagnostics.lines().count { "'app'" in it })
        assertContains(result.diagnostics, "строка 3")

        val captured = Captured()
        val error = assertFailsWith<SourceException> { execute(once(file), echo, captured = captured) }
        assertContains(error.message!!, "строка 2")
        assertEquals(emptyList(), captured.lines.filter { "end" in it })
    }

    @Test fun `missing file is a source error`() = test {
        val error = assertFailsWith<SourceException> { execute(once("$dir/none"), echo) }
        assertEquals("app", error.source)
    }

    @Test fun `FOLLOW waits for newline, does not block other sources and stops without END`() = test {
        val input = dir.resolve("in").also { dir.file("in", "{\"text\":\"a\"}\n{\"text\":") }
        val other = dir.file("other", "{\"text\":\"other\"}")
        val inputs = sources {
            file("app") { path = input.toString(); mode = FOLLOW; invalid = FAIL }
            file("other") { path = other; mode = ONCE; invalid = FAIL }
        }
        val captured = Captured()
        coroutineScope {
            val job = launch { execute(inputs, echo, captured = captured) }
            eventually { captured.lines.size == 2 }
            input.appendText("\"b\"}")
            delay(300.milliseconds)
            assertEquals(2, captured.lines.size)
            input.appendText("\n")
            eventually { "echo\t2\t2\tb" in captured.lines }
            job.cancelAndJoin()
        }
        assertEquals(3, captured.lines.size)
    }
}
