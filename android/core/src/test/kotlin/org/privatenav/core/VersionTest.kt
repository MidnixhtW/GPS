package org.privatenav.core

import org.junit.Assert.assertEquals
import org.junit.Test

class VersionTest {
    @Test fun versionIsSet() = assertEquals("2.0.0", CoreVersion.NAME)
}
