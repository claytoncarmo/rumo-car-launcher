package app.rumo.device

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import app.rumo.core.Radar
import app.rumo.core.RadarWatch
import app.rumo.shared.Alerts

/**
 * Bipes de radar com o Rumo fora da tela (o Android Auto ou outro app na frente): um serviço em primeiro plano, com
 * notificação, que a tela inicial liga no onStop e desliga no onStart. Só os bipes de "acima do limite do radar"
 * (o aviso de entrada fica para quando o Rumo está na tela) e só com a velocidade do GPS (o scanner OBD2 é largado
 * fora da tela). No teste de 01/12/2026, com o ZLINK tocando música, os sons no canal de alarme tocaram por cima (a
 * música abaixou e voltou), a fonte de áudio não mudou, o GPS seguiu dando uma posição por segundo e o firmware não
 * encerrou o Rumo.
 */
class RadarBackgroundService : Service() {
    /** O que a tela inicial passa ao serviço: os radares (lidos a cada posição) e os ajustes dos avisos. */
    class Config(val radars: () -> List<Radar>, val zoneM: Int, val marginKmh: Int, val log: (String) -> Unit)

    private var cfg: Config? = null
    private var alerts: Alerts? = null
    private var gps: Gps? = null
    private val watch = RadarWatch()
    private var beeping = false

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
            config?.log("[fora da tela] os bipes não ligaram: $e")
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
            val a = Alerts(this) { c.log("[fora da tela] som: $it") }
            alerts = a
            gps = Gps(this, ::onGps).also { it.start() }
            c.log("[fora da tela] bipes de radar ligados (GPS) ${a.audioState()}")
        }
        cfg = c
        return START_NOT_STICKY
    }

    private fun onGps(info: GpsInfo, fix: Boolean) {
        val c = cfg ?: return
        val lat = info.lat
        val lon = info.lon
        if (info.status != GpsStatus.OK || lat == null || lon == null) {
            beeps(null, null)
            return
        }
        if (!fix) return
        val speed = info.speedKmh ?: 0
        val entered = watch.update(lat, lon, info.bearing, speed, c.radars())
        val alert = watch.current
        val r = alert?.radar
        if (entered && r != null) c.log("[fora da tela] radar: entrou id=${r.id} a ${alert.distanceM} m, vel=$speed limite=${r.limit}")
        beeps(alert?.takeIf { it.sound }?.closeness(watch.zoneM), speed)
    }

    private fun beeps(k: Float?, speed: Int?) {
        alerts?.alarm(k)
        val on = k != null
        if (on != beeping) {
            beeping = on
            cfg?.log(if (on) "[fora da tela] radar: bipes pedidos (vel=$speed)" else "[fora da tela] radar: bipes não pedidos mais (vel=$speed)")
        }
    }

    private fun finish() {
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        alerts?.stop()
        gps?.stop()
        cfg?.log("[fora da tela] bipes de radar desligados")
        cfg = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, "Bipes de radar", NotificationManager.IMPORTANCE_LOW))
        // Tocar na notificação volta para o Rumo
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Rumo")
            .setContentText("Bipes de radar ligados")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "radar_beeps"
        private const val NOTIFICATION_ID = 8

        @Volatile private var config: Config? = null
        // O serviço rodando (mesmo processo, thread principal): para parar sem stopService (ver onStartCommand)
        private var instance: RadarBackgroundService? = null

        /** Liga (ou atualiza) os bipes fora da tela. */
        fun start(context: Context, config: Config) {
            this.config = config
            context.startForegroundService(Intent(context, RadarBackgroundService::class.java))
        }

        /** Desliga (na thread principal). Um pedido ainda não começado para sozinho ao ver que não há configuração. */
        fun stop() {
            config = null
            instance?.finish()
        }
    }
}
