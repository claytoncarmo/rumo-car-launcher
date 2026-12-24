package app.rumo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleTrackTest {
    private val lat0 = -27.0
    private val lon0 = -49.0
    private val dLon = 1.0 / (Geo.M_PER_DEG_LON * kotlin.math.cos(Math.toRadians(lat0)))

    private fun radarAt(m: Int, limit: Int = 60, id: Long = m.toLong()) = Radar(id, lat0, lon0 + m * dLon, limit, 90)

    // Uma posição por segundo, para leste
    private fun BubbleTrack.at(m: Int, speed: Int, radars: List<Radar>, now: Long, bearing: Float = 90f) =
        onFix(lat0, lon0 + m * dLon, bearing, speed, radars, now)

    @Test
    fun showsFromTheZoneEvenBelowTheLimit() {
        val t = BubbleTrack(300)
        val radars = listOf(radarAt(400))
        t.at(50, 50, radars, 0)
        assertNull(t.view(0))
        t.at(110, 50, radars, 1_000)
        assertEquals(BubbleView(60, 50, 289), t.view(1_000))
        assertFalse(t.view(1_000)!!.over)
        // O velocímetro muda entre duas posições
        t.onSpeed(61)
        assertTrue(t.view(1_500)!!.over)
    }

    @Test
    fun holdsThePassingSpeedForFiveSeconds() {
        val t = BubbleTrack(300)
        val radars = listOf(radarAt(400))
        t.at(300, 50, radars, 0)
        t.at(395, 55, radars, 1_000)
        // Passou: 5 m antes a 55 km/h, 10 m depois a 70 km/h
        assertTrue(t.at(410, 70, radars, 2_000))
        assertEquals(BubbleView(60, 55, null), t.view(2_000))
        t.onSpeed(80)
        t.at(430, 80, radars, 3_000)
        assertEquals(BubbleView(60, 55, null), t.view(6_999))
        assertNull(t.view(7_000))
    }

    @Test
    fun usesTheSpeedOfTheClosestFix() {
        val t = BubbleTrack(300)
        val radars = listOf(radarAt(400))
        t.at(375, 90, radars, 0)
        assertTrue(t.at(402, 60, radars, 1_000))
        assertEquals(60, t.view(1_000)!!.speedKmh)
    }

    @Test
    fun bendInTheRoadDoesNotHideIt() {
        val t = BubbleTrack(300)
        val radars = listOf(radarAt(400))
        t.at(150, 50, radars, 0)
        // A rua faz uma curva: o radar sai do rumo por um momento
        t.at(170, 50, radars, 1_000, bearing = 140f)
        assertNotNull(t.view(1_000))
    }

    @Test
    fun anotherStreetHidesItWithoutHolding() {
        val t = BubbleTrack(300)
        val radars = listOf(radarAt(400))
        t.at(200, 50, radars, 0)
        // Deu meia-volta longe do radar
        assertFalse(t.at(140, 50, radars, 5_000, bearing = 270f))
        assertNull(t.view(5_000))
    }

    @Test
    fun speedBumpBeforeTheRadarDoesNotTakeItsPlace() {
        val t = BubbleTrack(300)
        val bump = Radar(9, lat0, lon0 + 200 * dLon, 0, 90, RadarKind.BUMP)
        t.at(150, 40, listOf(bump, radarAt(400)), 0)
        assertEquals(60, t.view(0)!!.limit)
    }

    @Test
    fun sameRadarTwiceIsOnePass() {
        val t = BubbleTrack(300)
        val radars = listOf(radarAt(400), radarAt(415))
        t.at(395, 55, radars, 0)
        assertTrue(t.at(408, 58, radars, 1_000))
        assertFalse(t.at(425, 65, radars, 2_000))
        assertEquals(55, t.view(5_999)!!.speedKmh)
        assertNull(t.view(6_000))
    }

    @Test
    fun nextRadarShowsAfterTheHold() {
        val t = BubbleTrack(300)
        val radars = listOf(radarAt(400, limit = 60), radarAt(600, limit = 40))
        t.at(395, 55, radars, 0)
        assertTrue(t.at(410, 55, radars, 1_000))
        assertEquals(60, t.view(1_000)!!.limit)
        t.at(480, 50, radars, 6_000)
        assertEquals(BubbleView(40, 50, 119), t.view(6_000))
    }

    @Test
    fun gpsLostHidesIt() {
        val t = BubbleTrack(300)
        t.at(200, 50, listOf(radarAt(400)), 0)
        t.onGpsLost()
        assertNull(t.view(0))
    }

    @Test
    fun disabledRadarLeavesAtOnce() {
        val t = BubbleTrack(300)
        val r = radarAt(400)
        t.at(200, 50, listOf(r), 0)
        assertEquals(r, t.shownRadar(0))
        t.drop(r)
        assertNull(t.view(0))
        // A lista sem ele chega depois
        t.at(210, 50, emptyList(), 1_000)
        assertNull(t.view(1_000))
    }

    @Test
    fun radarOfAnotherRoadHasNoBubble() {
        val t = BubbleTrack(300)
        val r = radarAt(400)
        t.at(200, 50, listOf(r), 0)
        // Só agora se soube que ele é da via ao lado
        t.onFix(lat0, lon0 + 210 * dLon, 90f, 50, listOf(r), 1_000, setOf(r.id))
        assertNull(t.view(1_000))
    }
}
