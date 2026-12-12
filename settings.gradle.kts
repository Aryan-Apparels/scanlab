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
        maven("https://download2.dynamsoft.com/maven/aar") {
            content { includeGroup("com.dynamsoft") }
        }
    }
}
rootProject.name = "pis-qr-lab"
include(":app")
