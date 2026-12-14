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
// versionCode = (major * 10_000 + minor * 100 + patch) * 10 + ABI digit. Minor and patch must stay below 100 or two
// versions would share a code; the build refuses them rather than ship a collision. (Major up to 21_474 fits in an Int.)
val coreVersionCode: Int = coreVersionName.split('.').map(String::toInt).let { (a, b, c) ->
    require(b in 0..99 && c in 0..99) { "Version $coreVersionName: minor and patch must be 0-99 for the versionCode scheme." }
    a * 10_000 + b * 100 + c
}

// Release signing: android/keystore.properties (gitignored) or PN_* environment variables. With neither,
// release APKs are built unsigned (the CI case). The key itself never lives in the repository.
data class ReleaseKey(val storeFile: File, val storePassword: String, val alias: String, val keyPassword: String)

val releaseKey: ReleaseKey? = run {
    val propsFile = rootProject.file("keystore.properties")
    if (propsFile.isFile) {
        val p = Properties().apply { propsFile.inputStream().use { load(it) } }
        val store = p.getProperty("storeFile")?.let { f -> File(f).let { if (it.isAbsolute) it else rootProject.file(f) } }
        if (store != null) {
            val missing = listOf("storePassword", "keyAlias", "keyPassword").filter { p.getProperty(it).isNullOrEmpty() }
            if (missing.isNotEmpty()) throw GradleException("keystore.properties: ${missing.joinToString()} is empty.")
            return@run ReleaseKey(store, p.getProperty("storePassword"), p.getProperty("keyAlias"), p.getProperty("keyPassword"))
        }
    }
    val env = System.getenv()
    val store = env["PN_KEYSTORE"]
    if (store != null) {
        val missing = listOf("PN_KEYSTORE_PASSWORD", "PN_KEY_ALIAS", "PN_KEY_PASSWORD").filter { env[it].isNullOrEmpty() }
        if (missing.isNotEmpty()) throw GradleException("PN_KEYSTORE is set but ${missing.joinToString()} is empty.")
        ReleaseKey(File(store), env["PN_KEYSTORE_PASSWORD"]!!, env["PN_KEY_ALIAS"]!!, env["PN_KEY_PASSWORD"]!!)
    } else {
        null
    }
}
if (releaseKey == null) logger.warn("Private Nav: no release key (keystore.properties or PN_KEYSTORE); release APKs will be unsigned.")

android {
    namespace = "org.privatenav.app"
    // Compose 1.13 needs API 37.1 or later to compile against; 37.2 is the latest stable platform.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    // The NDK is used only to strip native debug symbols (valhalla-mobile ships its .so with them: 133 MB vs 7.6 MB).
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "org.privatenav.app"
        minSdk = 26
        targetSdk = 37
        versionCode = coreVersionCode * 10
        versionName = coreVersionName
        buildConfigField("String", "SOURCE_URL", "\"https://github.com/MidnixhtW/GPS\"")
        // Device tests (spec §12): the on-device routing check on the committed fixture pack.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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

    packaging {
        // Native libraries stay uncompressed and 16 KB aligned in the APK and are mapped from it, not extracted.
        jniLibs {
            useLegacyPackaging = false
            // x86 (32-bit) isn't one of the split ABIs: the universal APK drops only its routing engine (8.4 MB). Such a
            // phone keeps the map and search and is told directions from its maps don't work there (EngineCache).
            excludes += "lib/x86/libvalhalla-wrapper.so"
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

// Per-ABI version codes: base * 10 + ABI digit (universal 0, armeabi-v7a 1, arm64-v8a 2, x86_64 3). The universal
// APK is deliberately the lowest code of a version, so a store or updater prefers the matching ABI APK.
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

// Robolectric runs on the host JVM, where the Android AAR's native SQLite can't load: the app's unit tests use the
// bundled driver's JVM jars instead (the same API and SQLite build), resolved here with JVM attributes.
val sqliteJvmForTests: Configuration by configurations.creating {
    isCanBeConsumed = false
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute, org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm)
    }
}
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "androidx.sqlite", module = "sqlite-bundled-android")
}

dependencies {
    sqliteJvmForTests(libs.sqlite.bundled)
    testRuntimeOnly(files(sqliteJvmForTests.filter { it.name.startsWith("sqlite-") }))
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
    implementation(libs.work.runtime.ktx)
    implementation(libs.valhalla.mobile)
    implementation(libs.sqlite.bundled)
    coreLibraryDesugaring(libs.desugar)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.work.testing)
    testImplementation(testFixtures(project(":core")))
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.ext.junit)
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.ui.test.manifest)
}

// Privacy guard: no tracker, ad, crash-reporting or Play Services module may be on any runtime classpath.
val forbiddenGroups = listOf(
    "com.google.android.gms", "com.google.firebase", "com.google.android.play",
    "com.google.android.datatransport", "com.crashlytics", "io.sentry", "com.bugsnag",
    "com.mapbox", "com.facebook", "com.amplitude", "com.segment", "com.appsflyer",
    "com.adjust", "io.branch", "ch.acra", "org.acra", "com.huawei.hms", "com.google.mlkit",
    "com.google.android.ump", "io.opentelemetry", "com.datadoghq", "com.newrelic",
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

// The module check above can't see trackers shaded or vendored into an allowed library, or added as files. So the
// release APK itself is also checked: permissions, exported components and a dex package scan (tools/check-apk.sh).
val verifyReleaseApk by tasks.registering {
    group = "verification"
    description = "Runs tools/check-apk.sh on every release APK (permissions, exports, dex scan, .so alignment, size)."
    dependsOn("assembleRelease")
    val script = rootProject.file("tools/check-apk.sh")
    val apkDir = layout.buildDirectory.dir("outputs/apk/release")
    doLast {
        val apks = apkDir.get().asFile.listFiles().orEmpty().filter { it.name.startsWith("app-") && it.name.endsWith(".apk") }
        if (apks.none { it.name.startsWith("app-universal-release") }) throw GradleException("No universal release APK in ${apkDir.get().asFile}")
        // The universal APK for the permission, export and dex checks; each ABI APK also for its size limit.
        for (apk in apks.sortedBy { it.name }) {
            val proc = ProcessBuilder("bash", script.path, apk.path).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            if (proc.waitFor() != 0) throw GradleException("check-apk.sh failed for ${apk.name}:\n$out")
            logger.lifecycle("verifyReleaseApk: ${apk.name} (${apk.length()} bytes) ${out.trim()}")
        }
    }
}

tasks.named("check") { dependsOn(verifyNoTrackers, verifyReleaseApk) }
