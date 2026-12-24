package app.rumo.core

import kotlin.math.abs

/**
 * Radares que o dono disse que não existem: continuam no mapa, apagados, sem aviso, bipe nem balão, até ele ativar de
 * novo. Ficam só no aparelho ([FILE], o mesmo formato dos pontos marcados, [UserPoints]).
 *
 * Guarda o lugar, e não o id do radar: o do MapaRadar é a linha do arquivo, que muda a cada atualização da base. Vale
 * para todo radar a até [SAME_M] do lugar, do mesmo tipo e no mesmo sentido: o mesmo radar costuma estar cadastrado mais
 * de uma vez (OSM e MapaRadar, ou como fixo e como móvel).
 */
object DisabledRadars {
    const val FILE = "disabled-radars.csv"
    const val HEADER = "# Rumo: radares desativados no aparelho. longitude,latitude,Tipo - limite kmh@limite,sentido (graus; vazio = os dois),dia\n"
    private const val SAME_M = 20.0
    private const val SAME_DEG = 45.0

    fun entry(r: Radar, date: String) = UserPoint(r.lat, r.lon, kindOf(r.kind), r.limit, r.bearing, date)

    /** Os que fiscalizam velocidade são um tipo só aqui; o radar do OSM não tem tipo e é guardado como fixo. */
    private fun kindOf(kind: Int) = if (kind == RadarKind.OSM) RadarKind.FIXED else kind
    private fun sameKind(a: Int, b: Int) = a == b || (a in RadarKind.ENFORCING && b in RadarKind.ENFORCING)

    fun matches(p: UserPoint, r: Radar): Boolean =
        abs(p.lat - r.lat) < 0.001 && abs(p.lon - r.lon) < 0.001 &&
            sameKind(p.kind, kindOf(r.kind)) &&
            (p.bearing < 0 || r.bearing < 0 || Geo.angleDiff(p.bearing.toDouble(), r.bearing.toDouble()) <= SAME_DEG) &&
            Geo.distanceM(p.lat, p.lon, r.lat, r.lon) <= SAME_M

    fun isDisabled(points: List<UserPoint>, r: Radar): Boolean = points.any { matches(it, r) }

    fun add(points: List<UserPoint>, r: Radar, date: String): List<UserPoint> =
        if (isDisabled(points, r)) points else points + entry(r, date)

    /** Ativa de novo: sai todo lugar que desativava este radar. */
    fun remove(points: List<UserPoint>, r: Radar): List<UserPoint> = points.filterNot { matches(it, r) }
}
