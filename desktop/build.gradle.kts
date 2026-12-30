// BookWatch for computers: the web page in a window of its own, on a database of its own. No server needed.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin { jvmToolchain(17) }

application {
    mainClass.set("com.bookwatch.desktop.MainKt")
    applicationName = "BookWatch"
}

dependencies {
    implementation(project(":desk"))
    implementation(libs.sqldelight.sqlite.driver)
    implementation(libs.ktor.client.java)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.jcefmaven)
    implementation(libs.jna.platform)
    testImplementation(libs.kotlin.test)
    testImplementation(project(":server"))
    testImplementation(project(path = ":server", configuration = "testClasses"))
    testImplementation(libs.embedded.postgres)
}

// ---- What people install: the app with its own Java and browser inside, so nothing else is needed.
// `:desktop:windowsApp` makes a folder that runs as it is; `:desktop:windowsInstaller` a setup file, which needs WiX 3
// (GitHub's Windows machines have it).
val appVersion = Regex("const val VERSION = \"(.+)\"").find(file("src/main/kotlin/com/bookwatch/desktop/Service.kt").readText())!!.groupValues[1]
val parts = layout.buildDirectory.dir("package/parts")
val iconFile = layout.buildDirectory.file("package/BookWatch.ico")

val packageParts by tasks.registering(Sync::class) {
    from(tasks.jar, configurations.runtimeClasspath)
    into(parts)
    preserve { include("browser/**") }
}
val packBrowser by tasks.registering(JavaExec::class) {
    description = "Puts the browser and the icon where the app is packed from."
    dependsOn(packageParts)
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.bookwatch.desktop.Pack")
    args(parts.get().dir("browser").asFile.path, iconFile.get().asFile.path)
}
fun packageAs(name: String, type: String, vararg more: String) = tasks.register<Exec>(name) {
    dependsOn(packBrowser)
    val out = layout.buildDirectory.dir("package/$type").get().asFile
    doFirst { out.deleteRecursively(); out.mkdirs() }
    val java = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(17) }
    executable = java.get().metadata.installationPath.file("bin/jpackage").asFile.path
    args("--type", type, "--name", "BookWatch", "--app-version", appVersion, "--vendor", "BookWatch", "--description", "BookWatch",
        "--icon", iconFile.get().asFile.path, "--input", parts.get().asFile.path, "--dest", out.path,
        "--main-jar", tasks.jar.get().archiveFileName.get(), "--main-class", "com.bookwatch.desktop.MainKt",
        "--java-options", "-Dbookwatch.browser=\$APPDIR/browser", "--java-options", "-Xmx1g", *more)
}
packageAs("windowsApp", "app-image")
// The same code in every version, so that a newer setup replaces the older app. The books are elsewhere and stay.
packageAs("windowsInstaller", "exe", "--win-per-user-install", "--win-menu", "--win-shortcut-prompt", "--win-dir-chooser", "--win-upgrade-uuid", "6f0a2f7e-3c58-4b1e-9d0a-5b8f1f6b7c21")

tasks.register<JavaExec>("trial") {
    description = "The desktop app without its window, on empty books; it prints the address to open in a browser."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.bookwatch.desktop.Trial")
}
