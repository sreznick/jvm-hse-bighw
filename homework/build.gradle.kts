import java.time.Duration

plugins {
    kotlin("jvm")
    application
}
kotlin { jvmToolchain(21) }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.10.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.1")
}
application { mainClass.set("ru.hse.logs.MainKt") }
tasks.test {
    useJUnitPlatform()
    timeout.set(Duration.ofSeconds(60))
}

tasks.named<JavaExec>("run") {
    workingDir(rootProject.projectDir)
    // Gradle читает вывод программы как UTF-8, а в Windows JVM по умолчанию пишет его в системной кодировке.
    jvmArgs("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
}
