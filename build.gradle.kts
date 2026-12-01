plugins {
    base
    kotlin("jvm") version "2.2.20" apply false
}
allprojects {
    group = "ru.hse.jvm"
    version = "1.0-SNAPSHOT"
    repositories { mavenCentral() }
}
tasks.named("build") { dependsOn(":homework:build", ":log-server:build") }
tasks.named("check") { dependsOn(":homework:check", ":log-server:check") }
tasks.named("clean") { dependsOn(":homework:clean", ":log-server:clean") }
