pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "LaPlaceReaderAndroid"
include(":laplace-ui")
project(":laplace-ui").projectDir = file("../../LaPlace-DesignSystem/android/laplace-ui")
include(":core")
include(":engine")
include(":services")
include(":app")
