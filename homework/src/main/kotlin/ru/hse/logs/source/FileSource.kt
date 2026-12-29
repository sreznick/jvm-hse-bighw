package ru.hse.logs.source

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import ru.hse.logs.dsl.ReadMode
import ru.hse.logs.engine.FileSourceConfig
import ru.hse.logs.model.SourceException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlin.time.Duration.Companion.milliseconds

/** Читает файл порциями: в памяти только буфер и одна собираемая строка. */
internal class FileSource(private val config: FileSourceConfig, private val emitter: RecordEmitter) {
    private val pending = ByteArrayOutputStream()
    private var lineNumber = 0L

    suspend fun run() {
        try {
            runInterruptible { Files.newInputStream(config.path) }.use { read(it) }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive() // прерванное при отмене чтение — не ошибка источника
            throw SourceException(config.name, "не удалось прочитать файл '${config.path}': $e", e)
        }
    }

    private suspend fun read(input: InputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val size = runInterruptible { input.read(buffer) }
            when {
                size >= 0 -> accept(buffer, size)
                config.mode == ReadMode.FOLLOW -> delay(FOLLOW_POLL)
                else -> break
            }
        }
        // При однократном чтении последняя строка может не иметь перевода строки.
        if (pending.size() > 0) emitLine()
    }

    /** Делим байты, а не символы: символ UTF-8 на границе порций не повредится, а байт '\n' в UTF-8 однозначен. */
    private suspend fun accept(buffer: ByteArray, size: Int) {
        var start = 0
        for (i in 0 until size) if (buffer[i] == NEWLINE) {
            pending.write(buffer, start, i - start)
            emitLine()
            start = i + 1
        }
        pending.write(buffer, start, size - start)
    }

    private suspend fun emitLine() {
        val bytes = pending.toByteArray()
        pending.reset()
        // '\r' перед переводом строки JSON-парсер считает обычным пробелом.
        emitter.emit(++lineNumber) { parseJson(bytes) }
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
        const val NEWLINE = '\n'.code.toByte()
        val FOLLOW_POLL = 100.milliseconds
    }
}
