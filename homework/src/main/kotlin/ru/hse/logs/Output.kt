package ru.hse.logs

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import kotlinx.coroutines.channels.ReceiveChannel

class OutputMessage(val destination: Destination, val lines: List<String>)

class OutputWriter(
    private val stdout: PrintStream,
    private val stderr: PrintStream,
    reports: List<ReportConfig>,
) : Closeable {
    private val files = mutableMapOf<File, OutputStream>()

    init {
        try {
            for (report in reports) {
                val destination = report.destination
                if (destination is Destination.File) files.getOrPut(destination.canonical()) { open(destination) }
            }
        } catch (e: IOException) {
            close()
            throw ProcessingException("Не удалось открыть файл отчёта: ${e.message}", e)
        }
    }

    suspend fun run(messages: ReceiveChannel<OutputMessage>) {
        for (message in messages) {
            try {
                write(message)
            } catch (e: IOException) {
                throw ProcessingException("Не удалось записать результат: ${e.message}", e)
            }
        }
    }

    override fun close() = files.values.forEach { it.close() }

    private fun write(message: OutputMessage) {
        val text = message.lines.joinToString("") { "$it\n" }
        when (val destination = message.destination) {
            Destination.Stdout -> stdout.printChecked(text)
            Destination.Stderr -> stderr.printChecked(text)
            is Destination.File -> files.getValue(destination.canonical()).write(text.toByteArray())
        }
    }

    private fun PrintStream.printChecked(text: String) {
        print(text)
        if (checkError()) throw IOException("поток вывода закрыт")
    }

    private fun open(destination: Destination.File): OutputStream {
        val file = destination.canonical()
        file.parentFile?.mkdirs()
        return FileOutputStream(file)
    }

    private fun Destination.File.canonical(): File = File(path).canonicalFile
}
