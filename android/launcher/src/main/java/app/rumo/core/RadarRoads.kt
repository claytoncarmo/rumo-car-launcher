package app.rumo.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/**
 * Radar na via ao lado (a marginal da rodovia, a pista paralela da avenida): está à frente e no mesmo rumo, mas não
 * fiscaliza quem vai por esta via. O [RadarWatch] só olha distância e rumo; aqui entram as vias do mapa.
 *
 * Segue a via do carro para a frente (de trecho em trecho; numa bifurcação, a mesma rua ou o mais reto) até passar pelo
 * radar e mede a que distância ele fica desse caminho. Se outra via, paralela, passa bem mais perto do radar, ele é
 * dela. Na dúvida o radar continua avisando: um aviso a mais incomoda, um a menos vira multa. São dúvidas: não saber em
 * que via o carro está (outra paralela quase tão perto dele), o caminho não chegar até o radar, o radar no meio das duas.
 *
 * Quem sai da rodovia para a marginal passa a ter o caminho pela marginal, e o radar dela volta a avisar.
 */
class RadarRoads {
    private enum class Side { OWN, OTHER, UNSURE }

    // Última certeza sobre cada radar por perto: uma posição ruim do GPS não muda o que já se sabia
    private val known = HashMap<Long, Side>()

    fun reset() = known.clear()

    /**
     * Os ids dos radares em volta que são de outra via. [road]: a via do carro ([RoadMatcher]). [runsIn]: os trechos de
     * via das células pedidas (só é chamada com algum radar por perto).
     */
    fun update(
        lat: Double, lon: Double, bearing: Float?, road: RoadMatch?, zoneM: Int, radars: List<Radar>,
        runsIn: (Set<Long>) -> List<Run>,
    ): Set<Long> {
        val reach = zoneM + REACH_EXTRA_M
        val maxDeg = reach / 90_000.0
        val near = radars.filter {
            abs(it.lat - lat) < maxDeg && abs(it.lon - lon) < maxDeg && Geo.distanceM(lat, lon, it.lat, it.lon) <= reach
        }
        known.keys.retainAll(near.mapTo(HashSet()) { it.id })
        if (near.isEmpty()) return emptySet()
        // Parado ou fora das vias: vale o que já se sabia
        if (road != null && bearing != null) {
            val ahead = near.filter {
                Geo.angleDiff(bearing.toDouble(), Geo.bearing(lat, lon, it.lat, it.lon)) <= AHEAD_DEG &&
                    (it.bearing < 0 || Geo.angleDiff(bearing.toDouble(), it.bearing.toDouble()) <= AHEAD_DEG)
            }
            if (ahead.isNotEmpty()) judge(lat, lon, road, ahead, runsIn)
        }
        return known.filterValues { it == Side.OTHER }.keys.toSet()
    }

    private fun judge(lat: Double, lon: Double, road: RoadMatch, ahead: List<Radar>, runsIn: (Set<Long>) -> List<Run>) {
        val cells = HashSet<Long>()
        var farthest = 0.0
        for (r in ahead) {
            val d = Geo.distanceM(lat, lon, r.lat, r.lon)
            farthest = max(farthest, d)
            cells += Geo.cellsAround((lat + r.lat) / 2, (lon + r.lon) / 2, d / 2 + CORRIDOR_M)
        }
        val plane = Plane(lat, lon)
        val runs = runsIn(cells)
        val path = Path.follow(plane, road, runs, farthest * 1.3 + CORRIDOR_M) ?: return
        if (path.carIsUnsure(plane, runs)) return
        for (r in ahead) {
            val side = path.sideOf(plane, r, road, runs)
            if (side != Side.UNSURE) known[r.id] = side
        }
    }

    /** Metros em volta do carro (x para leste, y para o norte). */
    private class Plane(private val lat: Double, private val lon: Double) {
        private val kx = cos(Math.toRadians(lat)) * Geo.M_PER_DEG_LON
        fun x(lonDeg: Double) = (lonDeg - lon) * kx
        fun y(latDeg: Double) = (latDeg - lat) * Geo.M_PER_DEG_LAT
        fun x(run: Run, i: Int) = x(run.lon[i] / 1e6)
        fun y(run: Run, i: Int) = y(run.lat[i] / 1e6)
    }

    /** Ponto de um segmento mais perto de outro ponto: a distância, a fração do segmento e o rumo dele. */
    private class Foot(val distance: Double, val t: Double, val x: Double, val y: Double, val heading: Double)

    /** O caminho provável do carro: os pontos da via dele, do trecho em que está para a frente. */
    private class Path(private val xs: DoubleArray, private val ys: DoubleArray, private val ways: List<Way>) {

        /** Outra via paralela passa quase tão perto do carro quanto a dele: não dá para saber em qual está. */
        fun carIsUnsure(plane: Plane, runs: List<Run>): Boolean {
            val own = foot(0.0, 0.0, xs[0], ys[0], xs[1], ys[1]) ?: return true
            var unsure = false
            eachSegment(plane, runs) { way, ax, ay, bx, by ->
                if (unsure) return@eachSegment
                val f = foot(0.0, 0.0, ax, ay, bx, by) ?: return@eachSegment
                // Só segmentos ao lado do carro (o pé cai dentro deles), no rumo dele e numa linha diferente da sua
                if (f.t <= 0.0 || f.t >= 1.0 || f.distance > own.distance + UNSURE_M) return@eachSegment
                if (!parallel(f.heading, own.heading)) return@eachSegment
                if (way.oneway && Geo.angleDiff(f.heading, own.heading) > 90) return@eachSegment
                if (hypot(f.x - own.x, f.y - own.y) < SAME_LINE_M) return@eachSegment
                unsure = true
            }
            return unsure
        }

        fun sideOf(plane: Plane, r: Radar, road: RoadMatch, runs: List<Run>): Side {
            val px = plane.x(r.lon)
            val py = plane.y(r.lat)
            var own: Foot? = null
            var at = 0
            for (i in 0 until xs.size - 1) {
                val f = foot(px, py, xs[i], ys[i], xs[i + 1], ys[i + 1]) ?: continue
                if (own == null || f.distance < own.distance) {
                    own = f
                    at = i
                }
            }
            if (own == null || own.distance > PARALLEL_MAX_M) return Side.UNSURE
            // O caminho acaba antes do radar (rua sem saída no mapa, falha no desenho)
            if (at == xs.size - 2 && own.t >= 1.0) return Side.UNSURE
            val ownWay = ways[at]
            var other: Foot? = null
            var otherWay: Way? = null
            eachSegment(plane, runs) { way, ax, ay, bx, by ->
                // Outra pista da mesma rua não é outra via
                if (sameRoad(way, ownWay)) return@eachSegment
                val f = foot(px, py, ax, ay, bx, by) ?: return@eachSegment
                val best = other
                if (f.distance > ON_ROAD_M || (best != null && f.distance >= best.distance)) return@eachSegment
                if (!parallel(f.heading, own.heading)) return@eachSegment
                // O próprio caminho, ou uma via que se junta a ele ali
                if (distanceTo(f.x, f.y) < SAME_LINE_M) return@eachSegment
                other = f
                otherWay = way
            }
            val o = other ?: return Side.OWN
            if (own.distance - o.distance < MARGIN_M) return if (own.distance <= o.distance) Side.OWN else Side.UNSURE
            // Pela placa, o radar é desta via, e não da outra (só com os dois limites conhecidos)
            val w = otherWay
            if (w != null && r.limit > 0 && !road.estimated && !w.fwdEstimated && r.limit == road.limit && r.limit != w.fwd) return Side.UNSURE
            return Side.OTHER
        }

        private fun distanceTo(x: Double, y: Double): Double {
            var best = Double.MAX_VALUE
            for (i in 0 until xs.size - 1) foot(x, y, xs[i], ys[i], xs[i + 1], ys[i + 1])?.let { if (it.distance < best) best = it.distance }
            return best
        }

        companion object {
            /** Segue a via do carro por até [length] metros; null se o trecho dele não está em [runs]. */
            fun follow(plane: Plane, road: RoadMatch, runs: List<Run>, length: Double): Path? {
                var run: Run? = null
                var i = 0
                var best = Double.MAX_VALUE
                for (r in runs) {
                    if (r.way.id != road.way.id) continue
                    for (k in 0 until r.lat.size - 1) {
                        val f = foot(0.0, 0.0, plane.x(r, k), plane.y(r, k), plane.x(r, k + 1), plane.y(r, k + 1)) ?: continue
                        if (f.distance < best) {
                            best = f.distance
                            run = r
                            i = k
                        }
                    }
                }
                var cur = run ?: return null
                var step = if (road.forward) 1 else -1
                if (step < 0) i++
                val xs = ArrayList<Double>()
                val ys = ArrayList<Double>()
                val ways = ArrayList<Way>()
                xs += plane.x(cur, i)
                ys += plane.y(cur, i)
                var walked = -hypot(xs[0], ys[0])
                while (walked < length && xs.size < MAX_POINTS) {
                    if (i + step !in cur.lat.indices) {
                        val heading = heading(xs[xs.size - 2], ys[ys.size - 2], xs.last(), ys.last())
                        val next = next(plane, runs, cur, i, heading) ?: break
                        cur = next.run
                        i = next.index
                        step = next.step
                    }
                    i += step
                    val x = plane.x(cur, i)
                    val y = plane.y(cur, i)
                    walked += hypot(x - xs.last(), y - ys.last())
                    xs += x
                    ys += y
                    ways += cur.way
                }
                return Path(xs.toDoubleArray(), ys.toDoubleArray(), ways)
            }

            private class Next(val run: Run, val index: Int, val step: Int)

            /** Por onde a via continua no fim de um trecho: a mesma via, a mesma rua ou, sem elas, a mais reta. */
            private fun next(plane: Plane, runs: List<Run>, cur: Run, i: Int, heading: Double): Next? {
                val lat = cur.lat[i]
                val lon = cur.lon[i]
                var best: Next? = null
                var bestScore = Double.MAX_VALUE
                for (r in runs) for (k in r.lat.indices) {
                    if (r.lat[k] != lat || r.lon[k] != lon) continue
                    for (step in intArrayOf(1, -1)) {
                        if (k + step !in r.lat.indices || (step < 0 && r.way.oneway)) continue
                        val turn = Geo.angleDiff(heading, heading(plane.x(r, k), plane.y(r, k), plane.x(r, k + step), plane.y(r, k + step)))
                        if (turn > MAX_TURN_DEG) continue
                        val score = turn - when {
                            r.way.id == cur.way.id -> 2 * SAME_ROAD_BONUS_DEG
                            sameRoad(r.way, cur.way) -> SAME_ROAD_BONUS_DEG
                            else -> 0.0
                        }
                        if (score < bestScore) {
                            bestScore = score
                            best = Next(r, k, step)
                        }
                    }
                }
                return best
            }
        }
    }

    companion object {
        /** Além da zona de aviso: decide um pouco antes de o radar entrar nela. */
        private const val REACH_EXTRA_M = 60.0
        private const val AHEAD_DEG = 60.0
        private const val CORRIDOR_M = 120.0
        private const val MAX_POINTS = 600
        /** Curva máxima de um trecho para o seguinte, e quanto a mesma rua vale contra uma mais reta (graus). */
        private const val MAX_TURN_DEG = 60.0
        private const val SAME_ROAD_BONUS_DEG = 45.0
        private const val PARALLEL_DEG = 30.0
        /** O radar está numa via se fica a até isto do desenho dela (várias faixas, e a posição do radar não é exata). */
        private const val ON_ROAD_M = 15.0
        /** Quanto a outra via tem que passar mais perto do radar que a do carro. */
        private const val MARGIN_M = 8.0
        /** Mais longe que isto, o caminho seguido não deve ser o da rua do radar: não decide. */
        private const val PARALLEL_MAX_M = 80.0
        private const val UNSURE_M = 3.0
        private const val SAME_LINE_M = 4.0

        private fun parallel(a: Double, b: Double): Boolean {
            val d = Geo.angleDiff(a, b)
            return d <= PARALLEL_DEG || d >= 180 - PARALLEL_DEG
        }

        private fun sameRoad(a: Way, b: Way): Boolean = a.id == b.id ||
            (!a.name.isNullOrBlank() && a.name == b.name) || (!a.ref.isNullOrBlank() && a.ref == b.ref)

        private fun heading(ax: Double, ay: Double, bx: Double, by: Double) = (Math.toDegrees(atan2(bx - ax, by - ay)) + 360) % 360

        private fun foot(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Foot? {
            val dx = bx - ax
            val dy = by - ay
            val l2 = dx * dx + dy * dy
            if (l2 == 0.0) return null
            val t = (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
            val x = ax + t * dx
            val y = ay + t * dy
            return Foot(hypot(px - x, py - y), t, x, y, heading(ax, ay, bx, by))
        }

        private inline fun eachSegment(plane: Plane, runs: List<Run>, block: (Way, Double, Double, Double, Double) -> Unit) {
            for (r in runs) {
                var ax = plane.x(r, 0)
                var ay = plane.y(r, 0)
                for (i in 1 until r.lat.size) {
                    val bx = plane.x(r, i)
                    val by = plane.y(r, i)
                    block(r.way, ax, ay, bx, by)
                    ax = bx
                    ay = by
                }
            }
        }
    }
}
