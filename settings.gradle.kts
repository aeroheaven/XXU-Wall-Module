pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Xposed API (compileOnly, never bundled)
        maven { url = uri("https://api.xposed.info/") }
    }
}
rootProject.name = "XXU-Wall-Module"
include(":app")
