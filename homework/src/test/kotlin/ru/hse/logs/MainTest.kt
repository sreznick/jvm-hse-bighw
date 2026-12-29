package ru.hse.logs

import ru.hse.logs.demo.DemoSettings
import ru.hse.logs.demo.demos
import ru.hse.logs.engine.validate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MainTest {
    @Test fun `all demos are valid`() {
        val settings = DemoSettings("in.log", "http://localhost:8080/logs", "reports")
        demos.forEach { validate(it.sources(settings), it.analyzers(), it.reports(settings)) }
    }

    @Test fun `arguments override environment`() {
        val environment = mapOf("LOG_FILE" to "env.log", "LOG_URL" to "http://env/")
        val (demo, settings) = parseArguments(listOf("mixed", "--file", "arg.log"), environment)
        assertEquals("mixed", demo.name)
        assertEquals("arg.log", settings.logFile)
        assertEquals("http://env/", settings.logUrl)
        for (args in listOf("unknown", "file --file", "file --what x", "file --file a --file b")) {
            assertFailsWith<IllegalArgumentException>(args) { parseArguments(args.split(" "), environment) }
        }
    }
}
