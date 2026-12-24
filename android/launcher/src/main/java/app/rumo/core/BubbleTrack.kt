package app.rumo.core

/**
 * O que o balão mostra: o limite do radar, a velocidade e a distância até ele em metros (null depois de passar);
 * [over]: acima do limite (em vermelho).
 */
data class BubbleView(val limit: Int, val speedKmh: Int, val distanceM: Int?) {
    val over: Boolean get() = speedKmh > limit
}

/**
 * Quando o balão do radar aparece e o que mostra. Entra com o radar na distância do aviso, em qualquer velocidade, e
 * segue o mesmo radar até o carro passar por ele; aí fica mais [HOLD_MS] com a velocidade da passagem.
 *
 * Tem o seu próprio [RadarWatch], só com os radares que fiscalizam velocidade: no dos bipes, uma lombada ou um pedágio
 * antes do radar tomaria o lugar dele. E segura o radar por conta própria: o [RadarWatch] larga um radar que saiu do
 * rumo (uma curva na rua), e o balão sumiria antes da hora. Os tempos são em ms de um relógio que só anda para a frente.
 */
class BubbleTrack(zoneM: Int = RadarSettings.ZONE_DEFAULT) {
    private val watch = RadarWatch(zoneM)
    private var source: List<Radar>? = null
    private var enforcing: List<Radar> = emptyList()

    private var radar: Radar? = null
    private var distanceM = 0.0
    private var closestM = 0.0
    private var speed = 0

    private var held: BubbleView? = null
    private var heldRadar: Radar? = null
    private var heldUntil = 0L

    var zoneM: Int
        get() = watch.zoneM
        set(value) {
            watch.zoneM = value
        }

    /** Com um radar à frente (fora os segundos depois da passagem). */
    val tracking: Boolean get() = radar != null

    /**
     * Uma posição nova; devolve true se o carro acabou de passar pelo radar (o balão fica por mais [HOLD_MS]). [skip]:
     * ids que não valem agora (os da via ao lado).
     */
    fun onFix(
        lat: Double, lon: Double, bearing: Float?, speedKmh: Int, radars: List<Radar>, nowMs: Long, skip: Set<Long> = emptySet(),
    ): Boolean {
        if (radars !== source) {
            source = radars
            enforcing = radars.filter { it.enforcesSpeed }
            // O radar pode ter acabado de sair da lista (desativado ou apagado)
            radar?.let { r -> if (enforcing.none { it.id == r.id }) radar = null }
        }
        if (radar?.id in skip) radar = null
        watch.update(lat, lon, bearing, speedKmh, enforcing, skip)
        var passed = false
        radar?.let { r ->
            val d = Geo.distanceM(lat, lon, r.lat, r.lon)
            val behind = bearing != null && Geo.angleDiff(bearing.toDouble(), Geo.bearing(lat, lon, r.lat, r.lon)) > PASSED_ANGLE
            when {
                behind && minOf(closestM, d) <= PASSED_M -> {
                    // A passagem foi entre a posição anterior e esta: vale a velocidade da mais perto do radar
                    passed = hold(r, if (distanceM <= d) speed else speedKmh, nowMs)
                    radar = null
                }
                // Foi para outra rua
                d > closestM + LEFT_M -> radar = null
                else -> {
                    distanceM = d
                    closestM = minOf(closestM, d)
                }
            }
        }
        speed = speedKmh
        val ahead = watch.current ?: return passed
        if (radar?.id != ahead.radar.id && (radar == null || ahead.distanceM < distanceM)) {
            radar = ahead.radar
            distanceM = ahead.distanceM.toDouble()
            closestM = distanceM
        }
        return passed
    }

    /** Leitura do velocímetro entre duas posições. */
    fun onSpeed(speedKmh: Int) {
        speed = speedKmh
    }

    /** O radar do balão agora (o que está à frente ou o da passagem). */
    fun shownRadar(nowMs: Long): Radar? = if (held != null && nowMs < heldUntil) heldRadar else radar

    /** Tira [r] do balão na hora (o dono o desativou). */
    fun drop(r: Radar) {
        if (heldRadar?.id == r.id) {
            held = null
            heldRadar = null
        }
        if (radar?.id == r.id) radar = null
    }

    /** Sem posição do GPS: não dá para saber onde está o radar. */
    fun onGpsLost() {
        radar = null
        watch.reset()
    }

    /** O que mostrar agora; null, sem balão. */
    fun view(nowMs: Long): BubbleView? {
        held?.let { if (nowMs < heldUntil) return it }
        held = null
        heldRadar = null
        return radar?.let { BubbleView(it.limit, speed, distanceM.toInt()) }
    }

    /** O mesmo radar cadastrado duas vezes (OSM e MapaRadar) é uma passagem só: vale a primeira. */
    private fun hold(r: Radar, speedKmh: Int, nowMs: Long): Boolean {
        val last = heldRadar
        if (last != null && nowMs < heldUntil && Geo.distanceM(last.lat, last.lon, r.lat, r.lon) <= SAME_M) return false
        held = BubbleView(r.limit, speedKmh, null)
        heldRadar = r
        heldUntil = nowMs + HOLD_MS
        return true
    }

    companion object {
        /** Quanto o balão fica depois de o carro passar pelo radar. */
        const val HOLD_MS = 5_000L
        /** Passou: o radar ficou de lado ou para trás (graus) depois de o carro chegar a esta distância dele. */
        private const val PASSED_ANGLE = 70.0
        private const val PASSED_M = 60.0
        /** Afastou-se isto do ponto mais perto sem passar pelo radar: outra rua. */
        private const val LEFT_M = 50.0
        private const val SAME_M = 60.0
    }
}
