package ru.hse.logserver

import java.nio.file.Path

internal enum class Scenario(val cliName: String) {
    DEMO("demo"), RETRY("retry"), EMPTY("empty"), SLOW("slow"),
    INVALID_RECORD("invalid-record"), INVALID_ENVELOPE("invalid-envelope"),
    OVERSIZED("oversized"), ENDLESS("endless");
}

internal data class Options(
    val host: String = "127.0.0.1",
    val port: Int = 8080,
    val pageSize: Int = 2,
    val scenario: Scenario = Scenario.DEMO,
    val input: Path? = null,
    val failures: Int = 2,
    val failureStatus: Int = 503,
    val delayMillis: Long = 1500,
    val payloadBytes: Int = 2 * 1024 * 1024,
) {
    init {
        require(host.isNotBlank()) { "--host не должен быть пустым" }
        require(port in 0..65535) { "--port: допустимы значения от 0 до 65535" }
        require(pageSize > 0) { "--page-size должен быть положительным" }
        require(failures >= 0) { "--failures не может быть отрицательным" }
        require(failureStatus == 429 || failureStatus in 500..599) { "--failure-status: 429 или 5xx" }
        require(delayMillis >= 0) { "--delay-ms не может быть отрицательным" }
        require(payloadBytes in 1..16 * 1024 * 1024) { "--payload-bytes: от 1 до 16777216" }
    }
}

internal fun parseOptions(args: Array<String>): Options {
    val supported = setOf("host", "port", "page-size", "scenario", "input", "failures", "failure-status", "delay-ms", "payload-bytes")
    require(args.size % 2 == 0) { "Ожидаются пары --параметр значение; см. --help" }
    val values = mutableMapOf<String, String>()
    args.toList().chunked(2).forEach { (key, value) ->
        require(key.startsWith("--") && key.drop(2) in supported) { "Неизвестный параметр: $key" }
        require(values.put(key.drop(2), value) == null) { "Параметр указан повторно: $key" }
    }
    fun int(name: String, default: Int): Int = values[name]?.let {
        requireNotNull(it.toIntOrNull()) { "--$name должен быть целым числом" }
    } ?: default
    val scenario = values["scenario"]?.let { name ->
        requireNotNull(Scenario.entries.find { it.cliName == name }) { "Неизвестный сценарий: $name" }
    } ?: Scenario.DEMO
    return Options(
        host = values["host"] ?: "127.0.0.1",
        port = int("port", 8080),
        pageSize = int("page-size", 2),
        scenario = scenario,
        input = values["input"]?.let(Path::of),
        failures = int("failures", 2),
        failureStatus = int("failure-status", 503),
        delayMillis = values["delay-ms"]?.let {
            requireNotNull(it.toLongOrNull()) { "--delay-ms должен быть целым числом" }
        } ?: 1500,
        payloadBytes = int("payload-bytes", 2 * 1024 * 1024),
    )
}
