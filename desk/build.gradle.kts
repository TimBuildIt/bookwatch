// The web page and the Kotlin behind it. The server and the desktop app both show it.
plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":shared"))
    implementation(libs.pdfbox)
    api(libs.logback)
}
