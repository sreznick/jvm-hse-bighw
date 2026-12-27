package ru.hse.logs

@DslMarker
annotation class LogDsl

class ConfigException(message: String) : Exception(message)
