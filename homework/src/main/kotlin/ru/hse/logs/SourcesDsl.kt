package ru.hse.logs

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

enum class FileMode { ONCE, FOLLOW }

enum class InvalidPolicy { FAIL, SKIP }

sealed interface SourceConfig {
    val name: String
    val invalid: InvalidPolicy
}

data class FileSourceConfig(
    override val name: String,
    val path: String,
    val mode: FileMode,
    override val invalid: InvalidPolicy,
) : SourceConfig

data class HttpSourceConfig(
    override val name: String,
    val url: String,
    val poll: Duration,
    val timeout: Duration,
    val retryAttempts: Int,
    val retryDelay: Duration,
    val maxResponseBytes: Int,
    override val invalid: InvalidPolicy,
) : SourceConfig

fun sources(block: SourcesBuilder.() -> Unit): List<SourceConfig> = SourcesBuilder().apply(block).build()

@LogDsl
class SourcesBuilder internal constructor() {
    private val sources = mutableListOf<SourceConfig>()

    fun file(name: String, block: FileSourceBuilder.() -> Unit) {
        sources += FileSourceBuilder(name).apply(block).build()
    }

    fun http(name: String, block: HttpSourceBuilder.() -> Unit) {
        sources += HttpSourceBuilder(name).apply(block).build()
    }

    internal fun build(): List<SourceConfig> = sources.toList()
}

@LogDsl
class FileSourceBuilder internal constructor(private val name: String) {
    val ONCE = FileMode.ONCE
    val FOLLOW = FileMode.FOLLOW
    val FAIL = InvalidPolicy.FAIL
    val SKIP = InvalidPolicy.SKIP

    var path: String? = null
    var mode: FileMode = ONCE
    var invalid: InvalidPolicy = FAIL

    internal fun build() = FileSourceConfig(
        name = name,
        path = path ?: throw ConfigException("Источник '$name': не задан обязательный параметр path"),
        mode = mode,
        invalid = invalid,
    )
}

@LogDsl
class HttpSourceBuilder internal constructor(private val name: String) {
    val FAIL = InvalidPolicy.FAIL
    val SKIP = InvalidPolicy.SKIP

    var url: String? = null
    var poll: Duration = 1.seconds
    var timeout: Duration = 10.seconds
    var maxResponseBytes: Int = 1024 * 1024
    var invalid: InvalidPolicy = FAIL
    private var retry = RetryBuilder()

    fun retry(block: RetryBuilder.() -> Unit) {
        retry = RetryBuilder().apply(block)
    }

    internal fun build() = HttpSourceConfig(
        name = name,
        url = url ?: throw ConfigException("Источник '$name': не задан обязательный параметр url"),
        poll = poll,
        timeout = timeout,
        retryAttempts = retry.attempts,
        retryDelay = retry.delay,
        maxResponseBytes = maxResponseBytes,
        invalid = invalid,
    )
}

@LogDsl
class RetryBuilder internal constructor() {
    var attempts: Int = 0
    var delay: Duration = 1.seconds
}
