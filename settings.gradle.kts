rootProject.name = "bookwatch"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

include(":shared")
include(":server")
// The container build has no Android SDK, so it leaves the app out.
if (System.getenv("BOOKWATCH_SERVER_ONLY") == null) include(":androidApp")
