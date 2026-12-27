package ru.hse.logs

import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--help"))) return println(usage())

    try {
        val pipeline = createPipeline(args)
        runBlocking {
            val job = launch { runPipeline(pipeline) }
            stopOnInterrupt(job)
        }
    } catch (_: CancellationException) {
    } catch (e: ConfigException) {
        System.err.println("Ошибка в настройках:\n${e.message}")
        exitProcess(2)
    } catch (e: Exception) {
        System.err.println("Ошибка: ${e.message}")
        exitProcess(1)
    }
}

private fun stopOnInterrupt(job: Job) {
    Runtime.getRuntime().addShutdownHook(
        Thread {
            job.cancel()
            runBlocking { withTimeoutOrNull(3.seconds) { job.join() } }
        },
    )
}

internal fun createPipeline(args: Array<String>): Pipeline {
    val name = args.firstOrNull() ?: "file"
    val demo = demos[name] ?: throw ConfigException("Неизвестный пример '$name'\n\n${usage()}")

    var options = DemoOptions()
    for (pair in args.drop(1).chunked(2)) {
        val value = pair.getOrNull(1) ?: throw ConfigException("Не указано значение для ${pair[0]}")
        options = when (pair[0]) {
            "--file" -> options.copy(file = value)
            "--url" -> options.copy(url = value)
            "--reports" -> options.copy(reportsDirectory = value)
            else -> throw ConfigException("Неизвестный параметр ${pair[0]}\n\n${usage()}")
        }
    }
    return demo.create(options)
}

private fun usage(): String {
    val defaults = DemoOptions()
    val examples = demos.entries.joinToString("\n") { (name, demo) -> "  ${name.padEnd(8)}${demo.description}" }
    return """
        |Запуск: gradlew :homework:run --args="<пример> [параметры]"
        |
        |Примеры:
        |$examples
        |
        |Параметры:
        |  --file путь       файл с логами (${defaults.file})
        |  --url адрес       адрес сервера (${defaults.url})
        |  --reports папка   куда писать отчёты (${defaults.reportsDirectory})
    """.trimMargin()
}
