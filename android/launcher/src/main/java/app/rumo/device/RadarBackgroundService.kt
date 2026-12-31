package app.rumo.device

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import app.rumo.core.Radar
import app.rumo.BuildConfig
import app.rumo.core.RadarAlert
import app.rumo.core.RadarRoads
import app.rumo.core.RadarWatch
import app.rumo.core.RoadMatcher
import app.rumo.shared.Alerts
import app.rumo.ui.ThemeMode
import java.time.LocalDateTime
import java.util.concurrent.Executors

/**
 * O que continua com o Rumo fora da tela (o Android Auto ou outro app na frente): um serviço em primeiro plano, com
 * notificação, que a tela inicial liga no onStop e desliga no onStart. Cada parte tem a sua chave ([Config]):
 * - os bipes de "acima do limite do radar" (o aviso de entrada fica para quando o Rumo está na tela);
 * - o balão com o limite do radar e a velocidade por cima do outro app ([RadarBubbleController]), da distância do
 *   aviso até passar pelo radar;
 * - a aba de volume na borda esquerda ([VolumeTab]);
 * - a leitura do carro: o scanner é da tela inicial ([ObdLink]); o serviço só mantém o processo vivo para ela seguir.
 *
 * A posição vem do GPS; a velocidade, do scanner quando ele está lendo ([Config.carSpeed]), senão do GPS. No teste de
 * 01/12/2026, com o ZLINK tocando música, os sons no canal de alarme tocaram por cima (a música abaixou e voltou), a
 * fonte de áudio não mudou, o GPS seguiu dando uma posição por segundo e o firmware não encerrou o Rumo.
 */
class RadarBackgroundService : Service() {
    /** O que a tela inicial passa ao serviço. */
    class Config(
        /** Os radares e as vias (lidos a cada posição); null sem os dados do mapa. */
        val data: MapData?,
        val zoneM: Int,
        val marginKmh: Int,
        val beeps: Boolean,
        val bubble: Boolean,
        /** Tema escolhido no app: o balão segue o mesmo, claro ou escuro. */
        val theme: ThemeMode,
        /** A aba de volume na borda esquerda. */
        val volume: Boolean,
        /** O rádio que a aba de volume mostra e comanda. */
        val tabRadio: TabRadio,
        /** O scanner continua lendo o carro. */
        val car: Boolean,
        /** Velocidade do carro pelo scanner, se lida há pouco; null vale a do GPS. */
        val carSpeed: () -> Int?,
        /** O dono disse, no balão, que este radar não existe. */
        val onMissing: (Radar) -> Unit,
        /** O Android recusou o serviço: nada continua fora da tela. */
        val onRefused: () -> Unit,
        val log: (String) -> Unit,
    )

    private var cfg: Config? = null
    private var alerts: Alerts? = null
    private var bubble: RadarBubbleController? = null
    private var volume: VolumeTab? = null
    private var gps: Gps? = null
    private val watch = RadarWatch()
    private var alert: RadarAlert? = null
    private var beeping = false
    private val handler = Handler(Looper.getMainLooper())

    // As vias vêm do banco: fora da thread principal. O resto (radar, bipes e balão) é nela
    private val roadsThread = Executors.newSingleThreadExecutor { Thread(it, "rumo-vias-fora") }
    private val matcher = RoadMatcher()
    private val radarRoads = RadarRoads()
    private var gpsOk = false
    private var otherRoad: Set<Long> = emptySet()
    // Desativados pelo balão: calados na hora, antes de a lista sem eles chegar
    private val missing = HashSet<Long>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Sempre primeiro: no Android 8 e 9, um serviço pedido em primeiro plano que para antes disto derruba o app
        // No Android 14 ou mais novo, o sistema recusa o serviço de localização se o app já não está em estado de usar
        // a posição (por exemplo, com a tela apagada ao sair): sem isto, a recusa derrubava o Rumo
        try {
            startForeground(NOTIFICATION_ID, notification())
        } catch (e: RuntimeException) {
            config?.let {
                it.log("[fora da tela] o serviço não ligou: $e")
                it.onRefused()
            }
            config = null
            stopSelf()
            return START_NOT_STICKY
        }
        val c = config
        if (c == null) {
            // O Rumo voltou à tela antes de o serviço começar
            finish()
            return START_NOT_STICKY
        }
        watch.zoneM = c.zoneM
        watch.marginKmh = c.marginKmh
        if (cfg == null) {
            cfg = c
            if (c.beeps) alerts = Alerts(this) { c.log("[fora da tela] som: $it") }
            if (c.bubble) {
                bubble = RadarBubbleController(this, { c.log("[fora da tela] $it") }, ::onRadarMissing).also { it.zoneM = c.zoneM }
            }
            if (c.volume) {
                volume = VolumeTab(this, c.tabRadio) { c.log("[fora da tela] $it") }.also { it.show() }
                themeTick.run()
            }
            // Só com a leitura do carro ligada, o GPS não faz falta
            if (c.beeps || c.bubble) gps = Gps(this, ::onGps).also { it.start() }
            c.log("[fora da tela] ligado: ${parts(c)} ${alerts?.audioState().orEmpty()}")
        }
        cfg = c
        return START_NOT_STICKY
    }

    /** O tema da aba de volume, que fica na tela mesmo sem posição do GPS (o farol pode acender a qualquer hora). */
    private val themeTick = object : Runnable {
        override fun run() {
            val c = cfg ?: return
            val systemNight = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            roadsThread.execute {
                val night = c.theme.night(
                    LocalDateTime.now().hour, systemNight, if (BuildConfig.PHONE) null else CarStatus.headlight(),
                )
                handler.post { volume?.night = night }
            }
            handler.postDelayed(this, THEME_EVERY_MS)
        }
    }

    private fun parts(c: Config) = listOfNotNull(
        "bipes de radar".takeIf { c.beeps }, "balão".takeIf { c.bubble }, "volume".takeIf { c.volume }, "leitura do carro".takeIf { c.car },
    ).joinToString(", ")

    private fun onGps(info: GpsInfo, fix: Boolean) {
        val c = cfg ?: return
        val lat = info.lat
        val lon = info.lon
        if (info.status != GpsStatus.OK || lat == null || lon == null) {
            gpsOk = false
            bubble?.onGpsLost()
            react(null, 0)
            return
        }
        if (!fix) return
        gpsOk = true
        val d = c.data ?: return
        val systemNight = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        roadsThread.execute {
            // O farol pode acender com o Rumo fora da tela: o balão acompanha
            val night = c.bubble && c.theme.night(
                LocalDateTime.now().hour, systemNight, if (BuildConfig.PHONE) null else CarStatus.headlight(),
            )
            val skip = try {
                val road = matcher.update(lat, lon, info.bearing, info.speedKmh ?: 0, d.runsNear(lat, lon, RoadMatcher.MAX_DISTANCE_M + 10))
                radarRoads.update(lat, lon, info.bearing, road, c.zoneM, d.radars, d::runsIn)
            } catch (e: RuntimeException) {
                // Banco fechado (a tela inicial acabou): sem as vias, todo radar à frente avisa
                emptySet()
            }
            handler.post {
                if (cfg != null && gpsOk) {
                    bubble?.night = night
                    onPosition(c, d, info, lat, lon, skip)
                }
            }
        }
    }

    private fun onPosition(c: Config, d: MapData, info: GpsInfo, lat: Double, lon: Double, skip: Set<Long>) {
        (skip - otherRoad).takeIf { it.isNotEmpty() }?.let { c.log("[fora da tela] radar: na via ao lado, sem aviso: $it") }
        otherRoad = skip
        val silent = skip + missing
        val speed = c.carSpeed() ?: info.speedKmh ?: 0
        val radars = d.radars
        val entered = watch.update(lat, lon, info.bearing, speed, radars, silent)
        val now = watch.current
        val r = now?.radar
        if (entered && r != null) c.log("[fora da tela] radar: entrou id=${r.id} a ${now.distanceM} m, vel=$speed limite=${r.limit}")
        bubble?.onFix(lat, lon, info.bearing, speed, radars, silent)
        react(now, speed)
    }

    /** Leitura nova do velocímetro: na zona de um radar, muda os bipes e o balão sem esperar a próxima posição. */
    private fun onCarReading(speedKmh: Int) {
        val cur = alert
        if (cur == null && bubble?.tracking != true) return
        bubble?.onSpeed(speedKmh)
        react(cur?.let { watch.withSpeed(it, speedKmh) }, speedKmh)
    }

    /** Os bipes, com o carro acima do limite do radar mais a margem, e o balão. */
    private fun react(now: RadarAlert?, speed: Int) {
        alert = now
        nearRadar = now != null || bubble?.tracking == true
        val over = now?.takeIf { it.sound }
        alerts?.alarm(over?.closeness(watch.zoneM))
        bubble?.show()
        val on = over != null
        if (on != beeping) {
            beeping = on
            cfg?.log("[fora da tela] radar: ${if (on) "acima do limite" else "não está mais acima do limite"} (vel=$speed)")
        }
    }

    /** "Radar não existe": cala já; a lista sem ele chega em seguida ([MapData.setDisabled]). */
    private fun onRadarMissing(r: Radar) {
        missing += r.id
        if (alert?.radar?.id == r.id) react(null, 0)
        cfg?.onMissing?.invoke(r)
        Toast.makeText(applicationContext, "Radar desativado. Para ativar de novo, toque nele no mapa do Rumo.", Toast.LENGTH_LONG).show()
    }

    private fun finish() {
        // Na hora: o Rumo já está na tela, e o onDestroy (com o resto) vem depois
        bubble?.close()
        bubble = null
        handler.removeCallbacks(themeTick)
        volume?.close()
        volume = null
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        nearRadar = false
        handler.removeCallbacksAndMessages(null)
        roadsThread.shutdown()
        alerts?.stop()
        bubble?.close()
        volume?.close()
        gps?.stop()
        cfg?.log("[fora da tela] desligado")
        cfg = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, "Rumo fora da tela", NotificationManager.IMPORTANCE_LOW))
        // Tocar na notificação volta para o Rumo
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Rumo")
            .setContentText(config?.let(::parts)?.takeIf { it.isNotEmpty() }?.let { "Ligado: $it" } ?: "Ligado fora da tela")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "radar_beeps"
        private const val NOTIFICATION_ID = 8
        private const val THEME_EVERY_MS = 3_000L

        @Volatile private var config: Config? = null
        // O serviço rodando (mesmo processo, thread principal): para parar sem stopService (ver onStartCommand)
        private var instance: RadarBackgroundService? = null

        /** Na zona de um radar agora (lido pela thread do scanner, que aí lê mais vezes). */
        @Volatile var nearRadar = false
            private set

        /** O que o serviço está mantendo fora da tela (para a medição de desempenho); null desligado. */
        fun activeParts(): String? = instance?.let { s -> s.cfg?.let(s::parts) }?.takeIf { it.isNotEmpty() }

        /** O scanner leu a velocidade do carro com o Rumo fora da tela (thread principal). */
        fun onCarSpeed(speedKmh: Int) {
            instance?.onCarReading(speedKmh)
        }

        /** Liga (ou atualiza) o que continua fora da tela. */
        fun start(context: Context, config: Config) {
            this.config = config
            context.startForegroundService(Intent(context, RadarBackgroundService::class.java))
        }

        /** A leitura do carro parou de vez: sem bipes, balão nem volume para cuidar, o serviço não tem mais o que fazer. */
        fun carStopped() {
            val c = instance?.cfg ?: config ?: return
            if (!c.beeps && !c.bubble && !c.volume) stop()
        }

        /** Desliga (na thread principal). Um pedido ainda não começado para sozinho ao ver que não há configuração. */
        fun stop() {
            config = null
            instance?.finish()
        }
    }
}
