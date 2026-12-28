plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// Building on a network drive is slow. Setting BOOKWATCH_BUILD_DIR puts all build output on a local disk instead.
System.getenv("BOOKWATCH_BUILD_DIR")?.let { dir ->
    allprojects { layout.buildDirectory.set(file(dir).resolve(if (path == ":") "root" else name)) }
}
