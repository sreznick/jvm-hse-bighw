package ru.hse.logs.output

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import ru.hse.logs.model.OutputException
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import java.nio.charset.Charset

/**
 * Получатель вывода с ограниченной очередью и единственным писателем.
 *
 * Элемент очереди — готовый фрагмент (строка результата или целый снимок). Пишет их по одному только [run],
 * поэтому фрагменты не перемешиваются. При заполненной очереди отправитель ждёт: так медленный получатель
 * притормаживает анализаторы, а через них и источники.
 */
internal class Sink(
    private val name: String,
    private val raw: OutputStream,
    private val charset: Charset,
    private val ownsStream: Boolean,
) : Closeable {
    private val queue = Channel<String>(CAPACITY)
    private val out = BufferedOutputStream(raw)

    suspend fun send(text: String) = queue.send(text)

    /** Для вызова из обычных (не suspend) пользовательских блоков. */
    fun sendBlocking(text: String) {
        queue.trySendBlocking(text).getOrThrow()
    }

    /** Больше фрагментов не будет; [run] допишет очередь и завершится. */
    fun complete() {
        queue.close()
    }

    suspend fun run() {
        try {
            for (first in queue) {
                runInterruptible {
                    var next: String? = first
                    while (next != null) {
                        out.write(next.toByteArray(charset))
                        next = queue.tryReceive().getOrNull()
                    }
                    // Очередь пуста — результаты должны быть видны сразу.
                    flush()
                }
            }
            if (ownsStream) runInterruptible { out.close() }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive() // прерванная при отмене запись — не ошибка вывода
            throw OutputException(name, e)
        }
    }

    private fun flush() {
        out.flush()
        // PrintStream не бросает исключений, а запоминает ошибку.
        if (raw is PrintStream && raw.checkError()) throw IOException("поток закрыт или недоступен")
    }

    /** Освобождает файл при любом исходе. Буфер здесь не сбрасываем: при успехе это уже сделал [run]. */
    override fun close() {
        if (ownsStream) try {
            raw.close()
        } catch (_: IOException) {
            // Данные либо уже записаны, либо программа завершается с другой ошибкой.
        }
    }

    private companion object {
        const val CAPACITY = 16
    }
}
