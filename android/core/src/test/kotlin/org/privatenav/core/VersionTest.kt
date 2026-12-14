package org.privatenav.core

import org.junit.Assert.assertEquals
import org.junit.Test

class VersionTest {
    @Test fun versionIsSet() = assertEquals("0.1.0", CoreVersion.NAME)
}
