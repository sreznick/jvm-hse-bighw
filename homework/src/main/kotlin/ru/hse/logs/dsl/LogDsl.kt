package ru.hse.logs.dsl

/** Запрещает неявно вызывать операции внешнего контекста DSL из вложенного блока. */
@DslMarker
@Target(AnnotationTarget.CLASS)
annotation class LogDsl
