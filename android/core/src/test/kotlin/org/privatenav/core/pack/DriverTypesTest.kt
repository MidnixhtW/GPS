package org.privatenav.core.pack

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The driver's exception class exists on the JVM but is a typealias on Android (app unit tests run the JVM build, so
 * they can't catch a mistake). Only PackDb.kt may name it; everything else uses [PackDbException].
 */
class DriverTypesTest {
    @Test fun onlyPackDbNamesTheDriverException() {
        val roots = listOf(File("src"), File("../app/src"))
        roots.forEach { assert(it.isDirectory) { "run from android/core: missing ${it.absolutePath}" } }
        assertEquals(true, roots.all { it.isDirectory })
        val offenders = roots.flatMap { r -> r.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
            .filter { it.name != "PackDb.kt" && it.name != "DriverTypesTest.kt" }
            .filter { f -> Regex("""\bSQLiteException\b""").containsMatchIn(f.readText()) }
            .map { it.path }
        assertEquals(emptyList<String>(), offenders)
    }
}
