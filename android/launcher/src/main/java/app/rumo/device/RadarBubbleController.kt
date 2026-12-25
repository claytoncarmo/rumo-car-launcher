package app.rumo.device

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.rumo.core.BubbleTrack
import app.rumo.core.Radar

/**
 * O balão do radar ([RadarBubble]) junto do que decide quando ele aparece ([BubbleTrack]). Usado pelo serviço, com o
 * Rumo fora da tela, e pela tela inicial, com uma folha por cima do mapa. Acompanha o radar mesmo escondido
 * ([visible]), para aparecer na hora. [onMissing]: o dono disse, no balão, que o radar não existe. Thread principal.
 */
class RadarBubbleController(
    context: Context,
    private val log: (String) -> Unit,
    private val onMissing: (Radar) -> Unit,
) {
    private val track = BubbleTrack()
    private val bubble = RadarBubble(context, log, ::onMenu, ::onRadarMissing)
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = Runnable { show() }
    /** O radar do balão quando o dono abriu o botão "Radar não existe": é dele que o botão fala, mesmo depois de passar. */
    private var menuRadar: Radar? = null

    var visible = true
        set(value) {
            field = value
            show()
        }

    var zoneM: Int
        get() = track.zoneM
        set(value) {
            track.zoneM = value
        }

    var night: Boolean
        get() = bubble.night
        set(value) {
            bubble.night = value
        }

    /** Com um radar à frente. */
    val tracking: Boolean get() = track.tracking

    /** Uma posição nova; [skip]: os radares que não valem agora. Depois, [show]. */
    fun onFix(lat: Double, lon: Double, bearing: Float?, speedKmh: Int, radars: List<Radar>, skip: Set<Long>) {
        val now = SystemClock.elapsedRealtime()
        if (!track.onFix(lat, lon, bearing, speedKmh, radars, now, skip)) return
        log("balão: passou pelo radar, fica mais ${BubbleTrack.HOLD_MS / 1000} s (vel=${track.view(now)?.speedKmh})")
        // Some na hora certa, sem depender da próxima posição
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, BubbleTrack.HOLD_MS + 50)
    }

    fun onSpeed(speedKmh: Int) = track.onSpeed(speedKmh)

    fun onGpsLost() {
        track.onGpsLost()
        show()
    }

    fun show() {
        val now = SystemClock.elapsedRealtime()
        val view = if (visible) track.view(now) else null
        if (visible && bubble.menuOpen) {
            // Com o botão à vista, o balão fica no radar tocado até ele fechar
            if (view != null && track.shownRadar(now)?.id == menuRadar?.id) bubble.show(view)
            return
        }
        if (view != null) bubble.show(view) else bubble.hide()
    }

    fun close() {
        handler.removeCallbacks(refresh)
        bubble.hide()
    }

    private fun onMenu(open: Boolean) {
        if (open) {
            menuRadar = track.shownRadar(SystemClock.elapsedRealtime())
        } else {
            menuRadar = null
            show()
        }
    }

    private fun onRadarMissing() {
        val r = menuRadar ?: return
        track.drop(r)
        onMissing(r)
        show()
    }
}
