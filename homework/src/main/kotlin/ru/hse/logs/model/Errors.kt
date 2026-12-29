package ru.hse.logs.model

/** Ожидаемая ошибка программы: сообщение предназначено для пользователя. */
sealed class LogAnalyzerException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Конфигурация некорректна. Обработка не начиналась, источники и файлы отчётов не открывались. */
class ConfigurationException(val problems: List<String>) :
    LogAnalyzerException(problems.joinToString("\n", "Некорректная конфигурация:\n") { "  - $it" })

/** Невосстановимая ошибка источника, в том числе некорректная запись при политике FAIL. */
class SourceException(val source: String, val problem: String, cause: Throwable? = null) :
    LogAnalyzerException("Источник '$source': $problem", cause)

/** Ошибка пользовательского блока. Исходное исключение доступно как [cause]. */
class AnalyzerException(
    val analyzer: String,
    val stage: String,
    val record: LogRecord?,
    cause: Throwable,
) : LogAnalyzerException(
    "Анализатор '$analyzer', $stage" + (record?.let { " ($it)" } ?: "") + ": " + (cause.message ?: cause.toString()),
    cause,
)

/** Не удалось открыть получатель или записать в него. */
class OutputException(val destination: String, cause: Throwable) :
    LogAnalyzerException("Ошибка записи в $destination: ${cause.message ?: cause}", cause)
