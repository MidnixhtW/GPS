plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "org.privatenav.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.privatenav.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 100
        versionName = "0.1.0"
        buildConfigField("String", "SOURCE_URL", "\"https://github.com/MidnixhtW/GPS\"")
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

// The community server list lives at the repo root and is copied into the APK; the app never downloads it.
abstract class CopyCommunityList : DefaultTask() {
    @get:InputFile abstract val source: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun copy() {
        val out = outputDir.get().asFile
        out.mkdirs()
        source.get().asFile.copyTo(out.resolve("community.json"), overwrite = true)
    }
}

val copyCommunityList by tasks.registering(CopyCommunityList::class) {
    source.set(rootProject.layout.projectDirectory.file("../servers/community.json"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyCommunityList, CopyCommunityList::outputDir)
    }
}

configurations.all {
    resolutionStrategy.dependencySubstitution {
        substitute(module("org.maplibre.gl:android-sdk")).using(module("org.maplibre.gl:android-sdk-opengl:${libs.versions.maplibre.get()}"))
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.ferrostar.core)
    implementation(libs.ferrostar.ui.compose)
    implementation(libs.ferrostar.ui.maplibre)
    implementation(libs.maplibre.compose)
    implementation(libs.okhttp)
    implementation(libs.datastore.preferences)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    coreLibraryDesugaring(libs.desugar)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.coroutines.test)
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.ui.test.manifest)
}

// Privacy guard: no tracker, ad, crash-reporting or Play Services module may be on any runtime classpath.
val forbiddenGroups = listOf(
    "com.google.android.gms", "com.google.firebase", "com.google.android.play",
    "com.google.android.datatransport", "com.crashlytics", "io.sentry", "com.bugsnag",
    "com.mapbox", "com.facebook", "com.amplitude", "com.segment", "com.appsflyer",
    "com.adjust", "io.branch",
)
val forbiddenModules = listOf("com.stadiamaps.ferrostar:google-play-services")

val verifyNoTrackers by tasks.registering {
    group = "verification"
    description = "Fails if a tracker, ad, crash-reporting or Play Services module is on a runtime classpath."
    val results = listOf("releaseRuntimeClasspath", "debugRuntimeClasspath").map { name ->
        configurations.named(name).map { c ->
            c.incoming.resolutionResult.allComponents.mapNotNull { comp ->
                (comp.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.let { "${it.group}:${it.module}" }
            }
        }
    }
    doLast {
        val bad = results.flatMap { it.get() }.filter { m ->
            forbiddenGroups.any { g -> m.substringBefore(':') == g || m.substringBefore(':').startsWith("$g.") } || m in forbiddenModules
        }.toSortedSet()
        if (bad.isNotEmpty()) throw GradleException("Forbidden tracker/Play Services modules: ${bad.joinToString()}")
        logger.lifecycle("verifyNoTrackers: OK")
    }
}

tasks.named("check") { dependsOn(verifyNoTrackers) }
