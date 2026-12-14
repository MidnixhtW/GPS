package org.privatenav.core.format

import org.junit.Assert.assertEquals
import org.junit.Test
import org.privatenav.core.settings.Units

class DistancesTest {
    @Test fun imperial() {
        assertEquals("500 ft", Distances.short(152.4, Units.MILES))
        assertEquals("50 ft", Distances.short(3.0, Units.MILES))
        assertEquals("6.2 mi", Distances.short(9978.0, Units.MILES))
        assertEquals("2 mi", Distances.short(3218.7, Units.MILES))
        assertEquals("12 mi", Distances.short(19312.0, Units.MILES))
        assertEquals("500 feet", Distances.long(152.4, Units.MILES))
        assertEquals("1 mile", Distances.long(1609.344, Units.MILES))
    }

    @Test fun metric() {
        assertEquals("150 m", Distances.short(149.0, Units.KILOMETERS))
        assertEquals("1.2 km", Distances.short(1200.0, Units.KILOMETERS))
        assertEquals("15 km", Distances.short(15_200.0, Units.KILOMETERS))
        assertEquals("150 meters", Distances.long(149.0, Units.KILOMETERS))
    }
}
