package app.rumo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarSpeedHoldTest {
    private val hold = CarSpeedHold()

    @Test
    fun usesTheCarFromTheFirstReading() {
        assertNull(hold.current(0))
        hold.onReading(42, 1_000)
        assertEquals(42, hold.current(1_000))
    }

    @Test
    fun keepsTheCarThroughALateReading() {
        hold.onReading(42, 0)
        assertEquals(42, hold.current(4_900))
        hold.onReading(40, 4_900)
        assertEquals(40, hold.current(4_900))
        assertNull(hold.current(9_900))
    }

    @Test
    fun comesBackFromGpsOnlyWithTwoReadingsInARow() {
        hold.onReading(42, 0)
        hold.onReading(30, 8_000)
        assertNull(hold.current(8_000))
        hold.onReading(31, 9_000)
        assertEquals(31, hold.current(9_000))
    }

    @Test
    fun sparseReadingsStayOnGpsInsteadOfAlternating() {
        hold.onReading(42, 0)
        for (at in listOf(6_000L, 12_000L, 18_000L)) {
            hold.onReading(50, at)
            assertNull(hold.current(at))
        }
    }
}
