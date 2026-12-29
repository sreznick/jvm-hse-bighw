package ru.hse.logs.engine

import ru.hse.logs.dsl.AnalyzerDescription
import ru.hse.logs.dsl.InvalidPolicy
import ru.hse.logs.dsl.ReadMode
import ru.hse.logs.dsl.Selection
import ru.hse.logs.dsl.Trigger
import java.net.URI
import java.nio.file.Path
import kotlin.time.Duration

/** Проверенная конфигурация: все обязательные значения заданы и корректны. */
internal class Config(
    val sources: List<SourceConfig>,
    val analyzers: List<AnalyzerDescription>,
    val reports: List<ReportConfig>,
)

internal sealed interface SourceConfig {
    val name: String
    val invalid: InvalidPolicy
}

internal class FileSourceConfig(
    override val name: String,
    val path: Path,
    val mode: ReadMode,
    override val invalid: InvalidPolicy,
) : SourceConfig

internal class HttpSourceConfig(
    override val name: String,
    val url: URI,
    val poll: Duration,
    val timeout: Duration,
    val attempts: Int,
    val retryDelay: Duration,
    val maxResponseBytes: Int,
    override val invalid: InvalidPolicy,
) : SourceConfig

internal class ReportConfig(
    val name: String,
    val analyzers: Set<String>,
    /** null — переменные в отчёт не включаются. */
    val variables: Selection?,
    /** null — счётчики в отчёт не включаются. */
    val counters: Selection?,
    val trigger: Trigger,
    val target: Target,
)

/** Получатель. Одинаковые получатели равны, поэтому разные отчёты в один файл делят один [Target]. */
internal sealed interface Target {
    data object Stdout : Target
    data object Stderr : Target
    data class File(val path: Path) : Target
}
