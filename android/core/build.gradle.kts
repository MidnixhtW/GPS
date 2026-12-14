import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // Test helpers shared with :app's tests (fixture packs, a tar writer): src/testFixtures.
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.serialization.json)
    api(libs.coroutines.core)
    api(libs.okhttp)
    // Ed25519 pack signatures, lightweight API only (no JCA provider is installed).
    implementation(libs.bcprov)
    // Pack databases (search.sqlite, data.sqlite) through SQLite built into the library, with FTS5: Android's own
    // SQLite may lack it. The JVM variant here; the app adds the Android one. api: PackDb's signature uses its types.
    api(libs.sqlite)
    implementation(libs.sqlite.bundled)
    testFixturesImplementation(libs.bcprov)
    testFixturesImplementation(libs.mockwebserver3)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.coroutines.test)
}

// The shared pack schema files live at the repo root (packs/schema) and are the single source for both languages:
// tests read them from the classpath under /pack/, copied here rather than duplicated in the module.
tasks.named<ProcessResources>("processTestResources") {
    from(rootProject.file("../packs/schema")) {
        include("signature-vector.json", "segment-key-vectors.json", "order-vectors.json", "data.sql", "search.sql")
        into("pack")
    }
    from(rootProject.file("../packs/schema/examples")) {
        include("manifest.json", "catalog.json")
        into("pack")
    }
}

// Test fixtures (shared with :app's tests) build search databases from the same schema file.
tasks.named<ProcessResources>("processTestFixturesResources") {
    from(rootProject.file("../packs/schema")) {
        include("search.sql", "data.sql")
        into("pack-fixtures")
    }
}

// The cross-language check (PipelineFixtureTest): bundle/tests/test_pack_kotlin_reads.py passes the folder of a pack
// the Python pipeline built, as -PfixturePack=<dir>. Without it the test is skipped.
tasks.withType<Test>().configureEach {
    val fixturePack = providers.gradleProperty("fixturePack").orNull
    if (fixturePack != null) {
        systemProperty("fixturePack", fixturePack)
        inputs.dir(fixturePack).withPropertyName("fixturePack")
    }
}
