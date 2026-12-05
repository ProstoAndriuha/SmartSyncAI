plugins {
    kotlin("jvm") version "2.1.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
    id("org.jetbrains.compose") version "1.8.2"
}
kotlin { jvmToolchain(21) }
dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
}
compose.desktop {
    application {
        mainClass = "smartsync.MainKt"
        nativeDistributions {
            packageVersion = "2.0.0"
            modules("java.sql", "java.net.http", "jdk.crypto.ec", "jdk.unsupported")
        }
    }
}
tasks.register<JavaExec>("smoke") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "smartsync.MainKt"
    args("--smoke")
}

tasks.register<JavaExec>("teamSmoke") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "smartsync.MainKt"
    args("--team-smoke")
}
