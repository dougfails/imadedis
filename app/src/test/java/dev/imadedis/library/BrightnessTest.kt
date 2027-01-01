package dev.imadedis.library

import dev.imadedis.launcher.Brightness
import org.junit.Assert.assertEquals
import org.junit.Test

class BrightnessTest {
    @Test fun linearLikeTheSystemSlider() {
        assertEquals(128, Brightness.toSetting(50))   // stored as (128 - 1) / 254 = 0.5
        assertEquals(255, Brightness.toSetting(100))
        assertEquals(1, Brightness.toSetting(0))
        assertEquals(25, Brightness.toPercent(64))    // what the Retroid showed for the old "50%"
        for (p in Brightness.LEVELS) assertEquals(p, Brightness.toPercent(Brightness.toSetting(p)))
    }
}
