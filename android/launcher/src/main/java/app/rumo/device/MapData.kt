package app.rumo.device

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.rumo.core.Contour
import app.rumo.core.DisabledRadars
import app.rumo.core.Geo
import app.rumo.core.MapaRadar
import app.rumo.core.RadarCache
import app.rumo.core.nearestWayHint
import app.rumo.core.Radar
import app.rumo.core.RadarKind
import app.rumo.core.Run
import app.rumo.core.UserPoint
import app.rumo.core.Way
import app.rumo.core.decodePoints
import app.rumo.core.decodePointsV1
import java.io.File
import java.io.IOException

/**
 * Pasta "Rumo" copiada para o aparelho (gerada pelo GitHub Actions, ver data/): `fonts/` e, em `regions/<estado>/`,
 * o map.pmtiles e o roads.db de cada estado instalado. Procura na memória interna e, se não achar, nos cartões e
 * pendrives. Vários estados valem ao mesmo tempo: o mapa desenha todos e as vias de todos entram na busca da rua atual,
 * então atravessar a divisa não muda nada.
 */
class MapData private constructor(val dir: File, private val regions: List<RegionData>) {

    /** Um map.pmtiles por estado instalado. */
    val mapFiles: List<File> = regions.mapNotNull { it.mapFile }

    /** Fontes dos nomes de rua (comuns a todos os estados). */
    val fontsDir = File(dir, "fonts")

    // Na divisa, os dois estados têm o mesmo radar (a folga de ~8 km se sobrepõe)
    private val osmRadars: List<Radar> = regions.flatMap { it.radars }.distinctBy { it.id }
    @Volatile private var baseRadars: List<Radar> = osmRadars
    @Volatile private var mineRadars: List<Radar> = emptyList()

    @Volatile private var disabledPoints: List<UserPoint> = emptyList()

    /**
     * Os que avisam: radares do OSM e, depois de [setMapaRadar], também os do MapaRadar, mais os pontos do usuário
     * ([setMine]), sem os que o dono desativou ([setDisabled]). Lida na thread do GPS: a lista é trocada inteira, nunca alterada.
     */
    @Volatile var radars: List<Radar> = osmRadars
        private set

    /** Os desativados pelo dono: não avisam, mas continuam no mapa. */
    @Volatile var disabled: List<Radar> = emptyList()
        private set

    /** Só os de base (OSM e MapaRadar) e só os do usuário: o mapa os desenha em fontes separadas. */
    val base: List<Radar> get() = baseRadars
    val mine: List<Radar> get() = mineRadars

    /** Troca os radares de base (OSM junto com o MapaRadar); os pontos do usuário continuam. */
    @Synchronized
    fun setMapaRadar(merged: List<Radar>) {
        baseRadars = merged
        combine()
    }

    /** Troca os pontos marcados pelo usuário (já como radares). */
    @Synchronized
    fun setMine(mine: List<Radar>) {
        mineRadars = mine
        combine()
    }

    /** Troca a lista de radares desativados (com dezenas de milhares de radares: chamar fora da thread principal). */
    @Synchronized
    fun setDisabled(points: List<UserPoint>) {
        disabledPoints = points
        combine()
    }

    private fun combine() {
        val all = baseRadars + mineRadars
        val points = disabledPoints
        val (off, on) = if (points.isEmpty()) emptyList<Radar>() to all else all.partition { DisabledRadars.isDisabled(points, it) }
        disabled = off
        radars = on
    }

    // Poucas células por vez: o carro anda ~1 célula por minuto a 60 km/h
    private val cells = object : LinkedHashMap<Long, List<Run>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<Run>>) = size > 48
    }

    /** Trechos de via a até [radiusM] do ponto. Chamar fora da thread principal. */
    fun runsNear(lat: Double, lon: Double, radiusM: Double): List<Run> = runsIn(Geo.cellsAround(lat, lon, radiusM))

    /** Trechos de via das células. Fora da thread principal; a tela inicial e o serviço de fora da tela chamam cada um da sua. */
    fun runsIn(wanted: Collection<Long>): List<Run> = synchronized(cells) {
        val out = ArrayList<Run>()
        for (c in wanted) out += cells.getOrPut(c) { loadCell(c) }
        out
    }

    fun close() = regions.forEach { it.close() }

    // Contornos dos estados instalados, lidos na primeira consulta (o arquivo tem alguns MB): pasta do estado → contorno
    private val contours: List<Pair<String, Contour>> by lazy {
        regions.mapNotNull { r -> r.contourFile()?.let { f -> Contour.parse(f.readText())?.let { r.id to it } } }
    }

    /** Estado instalado (o id da pasta, que é a sigla: "sc") em que cai o ponto, ou null. Fora da thread principal. */
    fun regionAt(lat: Double, lon: Double): String? = contours.firstOrNull { it.second.contains(lat, lon) }?.first

    /**
     * Junta o `maparadar.csv` original (pasta Rumo) com os radares do OSM: recorta pelos contornos dos estados
     * instalados e acha, em cada ponto, o sentido da via. É o processamento no aparelho (a licença não deixa publicar
     * nada derivado do arquivo). Demora alguns segundos, então o resultado fica em [cacheFile] e só se refaz quando o
     * CSV ou os dados dos estados mudam. Null se não há CSV ou nenhum contorno. Chamar fora da thread principal.
     */
    fun loadMapaRadar(cacheFile: File): List<Radar>? {
        val csv = File(dir, MAPARADAR).takeIf { it.isFile } ?: return null
        val signature = "${csv.length()}:${csv.lastModified()}" + regions.joinToString("") { "|" + it.signature() }
        try {
            if (cacheFile.isFile) RadarCache.decode(cacheFile.readBytes(), signature)?.let { return it }
        } catch (e: IOException) {
            // cache ilegível: refaz
        }
        val contours = regions.mapNotNull { it.contourFile()?.let { f -> Contour.parse(f.readText()) } }
        if (contours.isEmpty()) return null
        val points = csv.bufferedReader().use { MapaRadar.read(it.lineSequence()) }
            .filter { p -> contours.any { it.contains(p.lat, p.lon) } }
            // Pontos vizinhos pedem as mesmas células de vias: ordenar poupa leituras do banco
            .sortedBy { Geo.cellOf(it.lat, it.lon) }
        val cells = object : LinkedHashMap<Long, List<Run>>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<Run>>) = size > 128
        }
        val merged = MapaRadar.merge(osmRadars, points) { lat, lon ->
            val runs = Geo.cellsAround(lat, lon, WAY_SEARCH_M).flatMap { c ->
                cells.getOrPut(c) { regions.flatMap { it.loadCell(c) } }
            }
            nearestWayHint(runs, lat, lon)
        }
        try {
            cacheFile.writeBytes(RadarCache.encode(signature, merged))
        } catch (e: IOException) {
            // sem cache, só refaz na próxima vez
        }
        return merged
    }

    private fun loadCell(cell: Long): List<Run> {
        if (regions.size == 1) return regions[0].loadCell(cell)
        // A mesma via pode estar nos dois estados vizinhos, na faixa de folga da divisa
        val seen = HashSet<Triple<Long, Int, Int>>()
        return regions.flatMap { it.loadCell(cell) }.filter { seen.add(Triple(it.way.id, it.lat.firstOrNull() ?: 0, it.lon.firstOrNull() ?: 0)) }
    }

    /** roads.db e map.pmtiles de um estado. */
    private class RegionData(dir: File, private val db: SQLiteDatabase?) {
        private val dir = dir
        val id: String = dir.name
        val mapFile: File? = File(dir, MAP).takeIf { it.isFile }

        fun contourFile(): File? = File(dir, CONTOUR).takeIf { it.isFile }

        /** Muda quando os dados do estado mudam (entra na assinatura do cache dos radares). */
        fun signature(): String {
            val roadsFile = File(dir, ROADS)
            return "${dir.name}:${roadsFile.length()}:${roadsFile.lastModified()}:${contourFile()?.length() ?: 0}"
        }
        val radars: List<Radar> = db?.let(::loadRadars) ?: emptyList()
        private val info: Map<String, String> = db?.let(::loadInfo) ?: emptyMap()

        // roads.db versão 1 guardava os pontos em pares int32; a 2 (data/roads.py) em diferenças com varint
        private val legacyPoints = (info["version"] ?: "1") == "1"

        // Vias já lidas, para os trechos de células vizinhas dividirem o mesmo objeto. Com limite: a junção com o
        // MapaRadar passa pelo estado inteiro e deixava todas na memória.
        private val ways = object : LinkedHashMap<Long, Way>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Way>) = size > MAX_WAYS
        }

        fun close() = db?.close()

        /** Trechos de uma célula com as vias, numa consulta só (antes, uma consulta a mais por via nova). */
        @Synchronized
        fun loadCell(cell: Long): List<Run> {
            val db = db ?: return emptyList()
            val out = ArrayList<Run>()
            db.rawQuery(
                "SELECT s.way, s.pts, w.name, w.ref, w.kind, w.oneway, w.fwd, w.bwd, w.est " +
                    "FROM segs s JOIN ways w ON w.id = s.way WHERE s.cell = ?",
                arrayOf(cell.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val way = ways.getOrPut(id) {
                        val est = c.getInt(8)
                        Way(
                            id = id,
                            name = c.getString(2),
                            ref = c.getString(3),
                            kind = c.getInt(4),
                            oneway = c.getInt(5) != 0,
                            fwd = c.getInt(6),
                            bwd = c.getInt(7),
                            fwdEstimated = est and 1 != 0,
                            bwdEstimated = est and 2 != 0,
                        )
                    }
                    val blob = c.getBlob(1)
                    val p = if (legacyPoints) decodePointsV1(blob) else decodePoints(blob)
                    out += Run(way, p.lat, p.lon)
                }
            }
            return out
        }
    }

    companion object {
        const val FOLDER = Storage.FOLDER
        const val REGIONS = "regions"
        const val MAP = "map.pmtiles"
        const val ROADS = "roads.db"
        const val CONTOUR = "contour.geojson"
        const val MAPARADAR = "maparadar.csv"
        private const val WAY_SEARCH_M = 45.0
        private const val MAX_WAYS = 8_000

        /** Abre a primeira pasta Rumo encontrada, ou null. Lê o disco: chamar fora da thread principal. */
        fun open(ctx: Context): MapData? {
            for (dir in candidates(ctx)) {
                val folders = File(dir, REGIONS).listFiles().orEmpty()
                    .filter { it.isDirectory && (File(it, ROADS).isFile || File(it, MAP).isFile) }
                    .sortedBy { it.name }
                if (folders.isEmpty()) continue
                return MapData(dir, folders.map { RegionData(it, openDb(File(it, ROADS))) })
            }
            return null
        }

        private fun openDb(file: File): SQLiteDatabase? {
            if (!file.isFile) return null
            return try {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            } catch (e: Exception) {
                null
            }
        }

        private fun candidates(ctx: Context): List<File> {
            // No celular, só a pasta do app (a única que o Android 11+ deixa ler); a cópia baixada vai para lá
            if (Storage.ownFolder) return listOf(Storage.rumoDir())
            val roots = mutableListOf(Storage.rumoDir().parentFile!!)
            ctx.getExternalFilesDir(null)?.let { roots += it }
            File("/storage").listFiles()?.filter { it.isDirectory && it.name != "emulated" && it.name != "self" }?.let { roots += it }
            File("/mnt/media_rw").listFiles()?.let { roots += it }
            return roots.map { File(it, FOLDER) }
        }

        private fun loadRadars(db: SQLiteDatabase): List<Radar> {
            val out = ArrayList<Radar>()
            // roads.db antigo não tem a coluna kind (tipo do ponto)
            val hasKind = db.rawQuery("PRAGMA table_info(radars)", null).use { c ->
                generateSequence { if (c.moveToNext()) c.getString(1) else null }.any { it == "kind" }
            }
            val sql = if (hasKind) "SELECT id, lat, lon, lim, bearing, kind FROM radars" else "SELECT id, lat, lon, lim, bearing FROM radars"
            db.rawQuery(sql, null).use { c ->
                while (c.moveToNext()) {
                    val kind = if (hasKind) c.getInt(5) else RadarKind.OSM
                    out += Radar(c.getLong(0), c.getDouble(1), c.getDouble(2), c.getInt(3), c.getInt(4), kind)
                }
            }
            return out
        }

        private fun loadInfo(db: SQLiteDatabase): Map<String, String> {
            val out = HashMap<String, String>()
            db.rawQuery("SELECT k, v FROM info", null).use { c ->
                while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
            }
            return out
        }
    }
}
