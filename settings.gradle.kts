pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "org.jetbrains.kotlin.jvm") {
                requested.version?.let { useModule("org.jetbrains.kotlin:kotlin-gradle-plugin:$it") }
            }
            if (requested.id.id == "org.jetbrains.kotlin.plugin.serialization") {
                requested.version?.let { useModule("org.jetbrains.kotlin:kotlin-serialization:$it") }
            }
            if (requested.id.id == "org.jetbrains.kotlin.plugin.compose") {
                requested.version?.let { useModule("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$it") }
            }
        }
    }

    repositories { google(); mavenCentral(); gradlePluginPortal() }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}

rootProject.name = "OldChat MD3"
include(":oldchat", ":app")
