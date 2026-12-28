import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

// The app and the server both show what changed in each version.
tasks.withType<ProcessResources>().matching { it.name == "jvmProcessResources" }.configureEach {
    from(rootProject.file("CHANGELOG.md")) { into("bookwatch") }
}

kotlin {
    // Android, the server and (later) the Windows app all use the JVM build, so this module needs no Android SDK.
    // iOS targets get added here once a Mac build host is available.
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        all { languageSettings.optIn("kotlin.uuid.ExperimentalUuidApi") }
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.datetime)
            api(libs.kotlinx.serialization.json)
            api(libs.sqldelight.runtime)
            api(libs.ktor.client.core)
        }
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.sqldelight.sqlite.driver)
        }
    }
}
