package app.rumo.device

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import app.rumo.shared.Alerts
import java.io.File
import kotlin.math.roundToInt

/**
 * Teste do som com o Android Auto (diagnóstico, Configurações da home › Diagnósticos): responde se dá para os bipes de
 * radar tocarem com o ZLINK na frente. Um serviço em primeiro plano (com notificação, como seria o de verdade) vive
 * [DURATION_MS], toca o aviso de entrada e os bipes do longe ao perto em [ROUNDS] e anota em `Rumo/aa-sound-test.log`
 * (copiado para o pendrive):
 * - a cada [STATUS_MS]: se o Rumo está na tela, a fonte de áudio (`sourceinfo`), quantas posições o GPS deu (o Android
 *   corta o GPS de app fora da tela; o serviço em primeiro plano deveria manter) e o estado do áudio;
 * - cada troca de fonte de áudio na hora em que acontece, e o que o som respondeu (foco, quadros tocados);
 * - "fim" se o Rumo chegou vivo ao final. Se o firmware encerrar o Rumo no meio, a abertura seguinte anota que o teste
 *   não terminou ([reportUnfinished]), com o último instante visto.
 */
class BackgroundSoundTestService : Service() {
    private val log = AlertLog(LOG, LOG_PREVIOUS)
    private val thread = HandlerThread("rumo-teste-aa").apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var alerts: Alerts
    private var sourceInfo: SourceInfo? = null
    private var lastSource: String? = null
    private var startedAt = 0L
    private var fixes = 0
    private var lastSpeed: Int? = null
    private var finished = false
    private val lm by lazy { getSystemService(Context.LOCATION_SERVICE) as LocationManager }
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    // No Android 9 a interface não tem implementação padrão destes métodos
    private val gps = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            fixes++
            lastSpeed = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else null
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (active) return START_NOT_STICKY
        active = true
        startForeground(NOTIFICATION_ID, notification())
        startedAt = SystemClock.elapsedRealtime()
        prefs.edit().putBoolean(KEY_RUNNING, true).putInt(KEY_LAST_S, 0).apply()
        log.copyEvery(this, COPY_MS) { pendrives(this) }
        alerts = Alerts(this) { log.add("som: $it") }
        handler.post(::begin)
        return START_NOT_STICKY
    }

    private fun begin() {
        lastSource = try {
            SourceInfo { name ->
                handler.post {
                    if (name != lastSource) {
                        lastSource = name
                        log.add("t=${elapsedS()}s fonte mudou: \"$name\" · ${screen()}")
                    }
                }
            }.also { sourceInfo = it }.start()
        } catch (e: Throwable) {
            null
        }
        log.add(
            "início do teste do som com o Android Auto: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
                "${screen()} · fonte \"${lastSource ?: "sem sourceinfo"}\" · ${alerts.audioState()}",
        )
        startGps()
        var at = STATUS_MS
        while (at < DURATION_MS) {
            handler.postDelayed(::status, at)
            at += STATUS_MS
        }
        ROUNDS.forEachIndexed { i, atMs -> handler.postDelayed({ round(i + 1) }, atMs) }
        handler.postDelayed(::finish, DURATION_MS)
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            log.add("gps: sem permissão")
            return
        }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, gps, thread.looper)
        } catch (e: Exception) {
            log.add("gps: não ligou ($e)")
        }
    }

    private fun status() {
        val s = elapsedS()
        prefs.edit().putInt(KEY_LAST_S, s).apply()
        log.add(
            "t=${s}s ${screen()} · fonte \"${lastSource ?: "?"}\" · gps $fixes posições em ${STATUS_MS / 1000} s" +
                (lastSpeed?.let { " ($it km/h)" } ?: "") + " · ${alerts.audioState()}",
        )
        fixes = 0
    }

    /** Aviso de entrada e, 1,5 s depois, os bipes do longe ao perto. */
    private fun round(n: Int) {
        log.add("t=${elapsedS()}s rodada $n: aviso de entrada · ${screen()} · fonte \"${lastSource ?: "?"}\"")
        alerts.chime()
        for (i in 0..BEEP_STEPS) {
            handler.postDelayed({
                if (i == 0) log.add("t=${elapsedS()}s rodada $n: bipes")
                alerts.alarm(i.toFloat() / BEEP_STEPS)
            }, CHIME_TO_BEEPS_MS + i * BEEP_STEP_MS)
        }
        handler.postDelayed({
            alerts.stop()
            log.add("t=${elapsedS()}s rodada $n: fim dos bipes · fonte \"${lastSource ?: "?"}\" · ${alerts.audioState()}")
        }, CHIME_TO_BEEPS_MS + (BEEP_STEPS + 1) * BEEP_STEP_MS)
    }

    private fun finish() {
        if (finished) return
        finished = true
        log.add("t=${elapsedS()}s fim: o Rumo continuou vivo o teste inteiro · ${screen()}")
        cleanup()
        stopSelf()
    }

    private fun cleanup() {
        handler.removeCallbacksAndMessages(null)
        if (::alerts.isInitialized) alerts.stop()
        try {
            lm.removeUpdates(gps)
        } catch (e: Exception) {
        }
        try {
            sourceInfo?.stop()
        } catch (e: Throwable) {
        }
        sourceInfo = null
        prefs.edit().putBoolean(KEY_RUNNING, false).apply()
        log.copyTo(this, pendrives(this))
    }

    override fun onDestroy() {
        if (!finished) {
            finished = true
            handler.post {
                log.add("t=${elapsedS()}s teste interrompido: o Android parou o serviço antes do fim")
                cleanup()
            }
        }
        active = false
        thread.quitSafely()
        super.onDestroy()
    }

    private fun elapsedS() = ((SystemClock.elapsedRealtime() - startedAt) / 1000).toInt()

    /** Se o Rumo está na tela ou só com o serviço (o ZLINK ou outro app na frente). */
    private fun screen(): String {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return when (info.importance) {
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "Rumo na tela"
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "Rumo fora da tela (serviço)"
            else -> "Rumo com importância ${info.importance}"
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, "Testes do Rumo", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Teste do som com o Android Auto")
            .setContentText("O aviso e os bipes tocam em 20 s e em 40 s")
            .setOngoing(true)
            .build()
    }

    companion object {
        const val LOG = "aa-sound-test.log"
        private const val LOG_PREVIOUS = "aa-sound-test-previous.log"
        private const val PREFS = "aa_sound_test"
        private const val KEY_RUNNING = "running"
        private const val KEY_LAST_S = "last_s"
        private const val CHANNEL = "rumo_tests"
        private const val NOTIFICATION_ID = 7
        const val DURATION_MS = 55_000L
        private const val STATUS_MS = 5_000L
        /** Duas rodadas: dá tempo de abrir o Android Auto e pôr música antes da primeira. */
        private val ROUNDS = listOf(20_000L, 40_000L)
        private const val CHIME_TO_BEEPS_MS = 1_500L
        private const val BEEP_STEPS = 12
        private const val BEEP_STEP_MS = 500L
        private const val COPY_MS = 10_000L

        /** Teste em andamento neste processo. */
        @Volatile var active = false
            private set

        private fun pendrives(context: Context): List<File> = context.getExternalFilesDirs(null).drop(1).filterNotNull()

        fun start(context: Context) {
            context.startForegroundService(Intent(context, BackgroundSoundTestService::class.java))
        }

        /**
         * Na abertura do Rumo: um teste marcado como em andamento sem estar rodando neste processo quer dizer que o Rumo
         * foi encerrado no meio dele (pelo firmware ou pelo Android). Anota no registro.
         */
        fun reportUnfinished(context: Context) {
            if (active) return
            val prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_RUNNING, false)) return
            val last = prefs.getInt(KEY_LAST_S, 0)
            prefs.edit().putBoolean(KEY_RUNNING, false).apply()
            val log = AlertLog(LOG, LOG_PREVIOUS)
            log.add("o teste não terminou: o Rumo foi encerrado no meio dele (o último registro foi em t=${last}s); o Rumo abriu de novo agora")
            log.copyTo(context, pendrives(context))
        }
    }
}
