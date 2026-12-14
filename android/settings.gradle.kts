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
        if (mirror != null) {
            maven(mirror)
            // valhalla-mobile is published only to Maven Central. Central itself is rate-limited here, so it is asked
            // only for that group, and only when the mirror doesn't have it.
            mavenCentral { content { includeGroup("io.github.rallista") } }
        } else {
            mavenCentral()
        }
    }
}

rootProject.name = "private-nav"
include(":core", ":app")
