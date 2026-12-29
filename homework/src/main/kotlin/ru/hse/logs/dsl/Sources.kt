package ru.hse.logs.dsl

import kotlin.time.Duration

enum class ReadMode { ONCE, FOLLOW }

enum class InvalidPolicy { FAIL, SKIP }

/** Описание источников. Незаданные параметры равны null; их проверяет `validate`. */
class SourcesDescription internal constructor(val sources: List<SourceDescription>)

sealed interface SourceDescription {
    val name: String
    val invalid: InvalidPolicy?
}

data class FileSourceDescription(
    override val name: String,
    val path: String?,
    val mode: ReadMode?,
    override val invalid: InvalidPolicy?,
) : SourceDescription

data class HttpSourceDescription(
    override val name: String,
    val url: String?,
    val poll: Duration?,
    val timeout: Duration?,
    /** По одному элементу на каждый объявленный блок `retry`. */
    val retries: List<RetryDescription>,
    val maxResponseBytes: Int?,
    override val invalid: InvalidPolicy?,
) : SourceDescription

data class RetryDescription(val attempts: Int?, val delay: Duration?)

/** Только строит описание: ни чтение, ни сетевые запросы здесь не начинаются. */
fun sources(block: SourcesBuilder.() -> Unit): SourcesDescription = SourcesBuilder().apply(block).build()

@LogDsl
class SourcesBuilder internal constructor() {
    private val sources = mutableListOf<SourceDescription>()

    fun file(name: String, block: FileSourceBuilder.() -> Unit) {
        sources += FileSourceBuilder(name).apply(block).build()
    }

    fun http(name: String, block: HttpSourceBuilder.() -> Unit) {
        sources += HttpSourceBuilder(name).apply(block).build()
    }

    internal fun build() = SourcesDescription(sources.toList())
}

@LogDsl
sealed class SourceBuilder {
    val FAIL: InvalidPolicy get() = InvalidPolicy.FAIL
    val SKIP: InvalidPolicy get() = InvalidPolicy.SKIP
    var invalid: InvalidPolicy? = null
}

class FileSourceBuilder internal constructor(private val name: String) : SourceBuilder() {
    val ONCE: ReadMode get() = ReadMode.ONCE
    val FOLLOW: ReadMode get() = ReadMode.FOLLOW
    var path: String? = null
    var mode: ReadMode? = null

    internal fun build() = FileSourceDescription(name, path, mode, invalid)
}

class HttpSourceBuilder internal constructor(private val name: String) : SourceBuilder() {
    var url: String? = null
    var poll: Duration? = null
    var timeout: Duration? = null
    var maxResponseBytes: Int? = null
    private val retries = mutableListOf<RetryDescription>()

    fun retry(block: RetryBuilder.() -> Unit) {
        retries += RetryBuilder().apply(block).build()
    }

    internal fun build() =
        HttpSourceDescription(name, url, poll, timeout, retries.toList(), maxResponseBytes, invalid)
}

@LogDsl
class RetryBuilder internal constructor() {
    var attempts: Int? = null
    var delay: Duration? = null

    internal fun build() = RetryDescription(attempts, delay)
}
