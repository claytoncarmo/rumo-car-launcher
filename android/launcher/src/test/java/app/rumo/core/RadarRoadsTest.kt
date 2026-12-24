package app.rumo.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Vias para leste, em metros a partir de um ponto: a rodovia em y = 0 e a marginal ao lado. */
class RadarRoadsTest {
    private val lat0 = -27.0
    private val lon0 = -49.0
    private fun lat(y: Double) = lat0 + y / Geo.M_PER_DEG_LAT
    private fun lon(x: Double) = Geo.offset(lat0, lon0, 90.0, x).second

    private fun way(id: Long, name: String?, limit: Int = 80) = Way(id, name, null, 1, true, limit, limit, false, false)
    private fun run(way: Way, vararg points: Pair<Double, Double>) = Run(
        way,
        IntArray(points.size) { Math.round(lat(points[it].second) * 1e6).toInt() },
        IntArray(points.size) { Math.round(lon(points[it].first) * 1e6).toInt() },
    )

    private val highway = way(1, "Rodovia")
    private val highwayRuns = listOf(run(highway, -500.0 to 0.0, 0.0 to 0.0), run(way(2, "Rodovia"), 0.0 to 0.0, 900.0 to 0.0))
    private fun side(y: Double) = run(way(3, "Marginal", 40), -500.0 to y, 900.0 to y)

    private fun radar(x: Double, y: Double, limit: Int = 40, bearing: Int = 90) = Radar(7, lat(y), lon(x), limit, bearing)

    private fun RadarRoads.at(x: Double, y: Double, runs: List<Run>, radar: Radar): Set<Long> {
        val road = RoadMatcher().update(lat(y), lon(x), 90f, 60, runs)
        return update(lat(y), lon(x), 90f, road, 300, listOf(radar)) { runs }
    }

    @Test
    fun radarOfTheSideRoadIsSkippedOnTheHighway() {
        assertEquals(setOf(7L), RadarRoads().at(-200.0, 0.0, highwayRuns + side(25.0), radar(80.0, 26.0)))
    }

    @Test
    fun sameRadarCountsForWhoDrivesOnTheSideRoad() {
        assertEquals(emptySet<Long>(), RadarRoads().at(-200.0, 25.0, highwayRuns + side(25.0), radar(80.0, 26.0)))
    }

    @Test
    fun ownRadarOnThePoleBesideTheRoadStillCounts() {
        // A 8 m do desenho da via, com a marginal mais longe dele
        assertEquals(emptySet<Long>(), RadarRoads().at(-200.0, 0.0, highwayRuns + side(25.0), radar(80.0, 8.0)))
    }

    @Test
    fun radarBetweenTheTwoRoadsStillCounts() {
        assertEquals(emptySet<Long>(), RadarRoads().at(-200.0, 0.0, highwayRuns + side(25.0), radar(80.0, 14.0)))
    }

    @Test
    fun otherCarriagewayOfTheSameRoadStillCounts() {
        val other = run(way(3, "Rodovia"), -500.0 to 25.0, 900.0 to 25.0)
        assertEquals(emptySet<Long>(), RadarRoads().at(-200.0, 0.0, highwayRuns + other, radar(80.0, 26.0)))
    }

    @Test
    fun crossingRoadDoesNotTakeTheRadar() {
        val crossing = run(way(4, "Transversal"), 80.0 to -200.0, 80.0 to 200.0)
        assertEquals(emptySet<Long>(), RadarRoads().at(-200.0, 0.0, highwayRuns + crossing, radar(80.0, 14.0)))
    }

    @Test
    fun curveAheadIsFollowed() {
        // A via vira 45°; o radar está nela depois da curva, e uma paralela ao primeiro trecho segue reto
        val road = listOf(run(highway, -500.0 to 0.0, 0.0 to 0.0), run(way(2, "Rodovia"), 0.0 to 0.0, 300.0 to 300.0))
        assertEquals(emptySet<Long>(), RadarRoads().at(-100.0, 0.0, road + side(25.0), radar(100.0, 102.0, bearing = 45)))
    }

    @Test
    fun withoutARoadTheRadarStillCounts() {
        assertEquals(emptySet<Long>(), RadarRoads().update(lat0, lon0, 90f, null, 300, listOf(radar(80.0, 26.0))) { emptyList() })
    }

    @Test
    fun aLostPositionKeepsWhatWasKnown() {
        val roads = RadarRoads()
        val runs = highwayRuns + side(25.0)
        val r = radar(80.0, 26.0)
        roads.at(-200.0, 0.0, runs, r)
        assertEquals(setOf(7L), roads.update(lat0, lon(-150.0), 90f, null, 300, listOf(r)) { runs })
        // Entrou na marginal: o radar dela volta a valer
        assertEquals(emptySet<Long>(), roads.at(-100.0, 25.0, runs, r))
    }
}
