package ru.hse.logs

import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.InputStream
import kotlinx.coroutines.delay

private const val FOLLOW_POLL_MS = 200L

suspend fun readFileLines(config: FileSourceConfig, onLine: suspend (number: Long, text: String) -> Unit) {
    FileInputStream(config.path).use { input ->
        val lines = LineReader(input)
        var number = 0L
        while (true) {
            val line = lines.next()
            when {
                line != null -> onLine(++number, line)
                config.mode == FileMode.FOLLOW -> delay(FOLLOW_POLL_MS)
                else -> {
                    lines.unfinished()?.let { onLine(++number, it) }
                    return
                }
            }
        }
    }
}

internal class LineReader(private val input: InputStream) {
    private val buffer = ByteArray(64 * 1024)
    private var position = 0
    private var limit = 0
    private val current = ByteArrayOutputStream()

    fun next(): String? {
        while (true) {
            if (position == limit) {
                position = 0
                limit = input.read(buffer).coerceAtLeast(0)
                if (limit == 0) return null
            }
            val start = position
            while (position < limit && buffer[position] != NEW_LINE) position++
            current.write(buffer, start, position - start)
            if (position < limit) {
                position++
                return takeCurrent()
            }
        }
    }

    fun unfinished(): String? = if (current.size() == 0) null else takeCurrent()

    private fun takeCurrent(): String = current.toString(Charsets.UTF_8).removeSuffix("\r").also { current.reset() }

    private companion object {
        const val NEW_LINE = '\n'.code.toByte()
    }
}
