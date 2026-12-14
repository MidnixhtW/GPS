import com.android.build.api.variant.FilterConfiguration
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// One version for the app and core, read from core's CoreVersion so they can't drift.
val coreVersionName: String = Regex("""NAME = "(\d+\.\d+\.\d+)"""")
    .find(rootProject.file("core/src/main/kotlin/org/privatenav/core/Version.kt").readText())!!.groupValues[1]
val coreVersionCode: Int = coreVersionName.split('.').map(String::toInt).let { (a, b, c) -> a * 10_000 + b * 100 + c }

// Release signing: android/keystore.properties (gitignored) or PN_* environment variables. With neither,
// release APKs are built unsigned (the CI case). The key itself never lives in the repository.
data class ReleaseKey(val storeFile: File, val storePassword: String, val alias: String, val keyPassword: String)

val releaseKey: ReleaseKey? = run {
    val propsFile = rootProject.file("keystore.properties")
    if (propsFile.isFile) {
        val p = Properties().apply { propsFile.inputStream().use { load(it) } }
        val store = p.getProperty("storeFile")?.let { f -> File(f).let { if (it.isAbsolute) it else rootProject.file(f) } }
        if (store != null) {
            return@run ReleaseKey(store, p.getProperty("storePassword", ""), p.getProperty("keyAlias", ""), p.getProperty("keyPassword", ""))
        }
    }
    val env = System.getenv()
    val store = env["PN_KEYSTORE"]
    if (store != null) {
        ReleaseKey(File(store), env["PN_KEYSTORE_PASSWORD"].orEmpty(), env["PN_KEY_ALIAS"].orEmpty(), env["PN_KEY_PASSWORD"].orEmpty())
    } else {
        null
    }
}
if (releaseKey == null) logger.warn("Private Nav: no release key (keystore.properties or PN_KEYSTORE); release APKs will be unsigned.")

android {
    namespace = "org.privatenav.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.privatenav.app"
        minSdk = 26
        targetSdk = 37
        versionCode = coreVersionCode * 10
        versionName = coreVersionName
        buildConfigField("String", "SOURCE_URL", "\"https://github.com/MidnixhtW/GPS\"")
    }

    signingConfigs {
        if (releaseKey != null) {
            create("release") {
                storeFile = releaseKey.storeFile
                storePassword = releaseKey.storePassword
                keyAlias = releaseKey.alias
                keyPassword = releaseKey.keyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (releaseKey != null) signingConfigs.getByName("release") else null
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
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

// Per-ABI version codes: base * 10 + ABI digit (universal 0, armeabi-v7a 1, arm64-v8a 2, x86_64 3).
val abiDigit = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 3)

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyCommunityList, CopyCommunityList::outputDir)
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
            output.versionCode.set(coreVersionCode * 10 + (abiDigit[abi] ?: 0))
        }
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
