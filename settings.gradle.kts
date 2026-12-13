pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        // Espelho público do Maven Central para reduzir falhas HTTP 429.
        maven {
            url = uri("https://maven-central-eu.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Espelho público do Maven Central antes do endpoint principal.
        maven {
            url = uri("https://maven-central-eu.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}

rootProject.name = "KurumiAndroid"
include(":app")
