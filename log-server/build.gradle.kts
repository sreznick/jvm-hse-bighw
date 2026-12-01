import java.time.Duration

plugins {
    kotlin("jvm")
    application
}
kotlin { jvmToolchain(21) }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.10.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.1")
}
application { mainClass.set("ru.hse.logserver.MainKt") }
tasks.test {
    useJUnitPlatform()
    timeout.set(Duration.ofSeconds(60))
}

tasks.named<JavaExec>("run") { workingDir(rootProject.projectDir) }
