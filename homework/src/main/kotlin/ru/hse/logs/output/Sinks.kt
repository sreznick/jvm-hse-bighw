package ru.hse.logs.output

import ru.hse.logs.engine.Target
import ru.hse.logs.model.OutputException
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files

/** Все получатели запуска: по одному [Sink] на поток или файл, сколько бы отчётов в него ни писало. */
internal class Sinks private constructor(private val sinks: Map<Target, Sink>) : Closeable {
    val all: Collection<Sink> get() = sinks.values
    val stdout: Sink get() = get(Target.Stdout)
    val stderr: Sink get() = get(Target.Stderr)

    operator fun get(target: Target): Sink = sinks.getValue(target)

    override fun close() = all.forEach { it.close() }

    companion object {
        /** Открывает получатели. Каждый файл очищается ровно один раз — здесь. */
        fun open(targets: Collection<Target>, stdout: OutputStream, stderr: OutputStream): Sinks {
            val sinks = LinkedHashMap<Target, Sink>()
            sinks[Target.Stdout] = standard("stdout", stdout)
            sinks[Target.Stderr] = standard("stderr", stderr)
            try {
                targets.filterIsInstance<Target.File>().distinct().forEach { sinks[it] = file(it) }
            } catch (e: OutputException) {
                sinks.values.forEach { it.close() }
                throw e
            }
            return Sinks(sinks)
        }

        private fun standard(name: String, stream: OutputStream) =
            Sink(name, stream, (stream as? PrintStream)?.charset() ?: UTF_8, ownsStream = false)

        private fun file(target: Target.File): Sink = try {
            target.path.parent?.let { Files.createDirectories(it) }
            // Без опций: создать файл либо очистить существующий.
            Sink("файл '${target.path}'", Files.newOutputStream(target.path), UTF_8, ownsStream = true)
        } catch (e: IOException) {
            throw OutputException("файл '${target.path}'", e)
        }
    }
}
