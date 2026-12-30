plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(17) }

application {
    mainClass.set("com.bookwatch.server.MainKt")
    applicationName = "bookwatch"
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":desk"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.compression)
    implementation(libs.postgres)
    implementation(libs.hikari)
    implementation(libs.pdfbox)
    implementation(libs.logback)
    // The web pages keep each person's data the way the phone does.
    implementation(libs.sqldelight.sqlite.driver)
    implementation(libs.ktor.client.cio)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.embedded.postgres)
}

// Each test class gets its own process with its own PostgreSQL.
tasks.test {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)
    // A failure on GitHub has to say what went wrong; nobody can look at the report there.
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        events("failed", "standard_out")
    }
}

tasks.register<JavaExec>("demo") {
    description = "Starts a server with made-up data on http://localhost:8099 (user \"owner\", password \"correct horse\")."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.bookwatch.server.Demo")
}

// The desktop app's tests sync with a real server too.
val testClasses by configurations.creating { extendsFrom(configurations.testImplementation.get()); isCanBeConsumed = true; isCanBeResolved = false }
val testJar by tasks.registering(Jar::class) { archiveClassifier.set("tests"); from(sourceSets.test.get().output) }
artifacts.add(testClasses.name, testJar)
