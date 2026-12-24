package app.rumo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisabledRadarsTest {
    private fun radar(eastM: Double = 0.0, limit: Int = 60, bearing: Int = 90, kind: Int = RadarKind.OSM, id: Long = 1): Radar {
        val (lat, lon) = Geo.offset(-27.0, -49.0, 90.0, eastM)
        return Radar(id, lat, lon, limit, bearing, kind)
    }

    @Test
    fun survivesSavingAndNewIds() {
        for (kind in listOf(RadarKind.OSM, RadarKind.FIXED, RadarKind.MOBILE, RadarKind.BUMP, RadarKind.POLICE, RadarKind.TOLL)) {
            val r = radar(kind = kind, limit = if (kind in RadarKind.ENFORCING) 60 else 0)
            val points = UserPoints.decode(UserPoints.encode(DisabledRadars.add(emptyList(), r, "2026-12-24"), DisabledRadars.HEADER))
            assertEquals(1, points.size)
            // A base nova do MapaRadar numera as linhas de novo
            assertTrue("tipo $kind", DisabledRadars.isDisabled(points, Radar(999, r.lat, r.lon, r.limit, r.bearing, r.kind)))
        }
    }

    @Test
    fun silencesTheSameRadarRegisteredTwice() {
        val points = DisabledRadars.add(emptyList(), radar(), "")
        assertTrue(DisabledRadars.isDisabled(points, radar(eastM = 15.0, kind = RadarKind.MOBILE, bearing = -1)))
        assertEquals(1, DisabledRadars.add(points, radar(eastM = 15.0), "").size)
    }

    @Test
    fun keepsOtherRadars() {
        val points = DisabledRadars.add(emptyList(), radar(), "")
        assertFalse(DisabledRadars.isDisabled(points, radar(eastM = 40.0)))
        assertFalse("sentido contrário", DisabledRadars.isDisabled(points, radar(bearing = 270)))
        assertFalse("outro tipo", DisabledRadars.isDisabled(points, radar(kind = RadarKind.BUMP, limit = 0)))
    }

    @Test
    fun enablesAgain() {
        val other = radar(eastM = 500.0)
        val points = DisabledRadars.add(DisabledRadars.add(emptyList(), radar(), ""), other, "")
        val left = DisabledRadars.remove(points, radar())
        assertFalse(DisabledRadars.isDisabled(left, radar()))
        assertTrue(DisabledRadars.isDisabled(left, other))
    }
}
