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
        val mirror = providers.gradleProperty("privatenav.mavenCentralMirror").orNull
        if (mirror != null) maven(mirror) else mavenCentral()
    }
}

rootProject.name = "private-nav"
include(":core", ":app")
