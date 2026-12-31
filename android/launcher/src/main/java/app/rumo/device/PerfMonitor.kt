package app.rumo.device

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import app.rumo.core.PerfSample
import app.rumo.core.PerfStats
import app.rumo.core.ThreadTicks
import java.io.File
import kotlin.math.max

/** Onde o Rumo está e o que está ligado agora. */
class PerfSituation(val place: String, val on: List<String>)

/**
 * Medição do desempenho (Rumo/performance.log): a cada 30 s uma linha com o processador e a memória do Rumo, o atraso
 * da tela dele e do aparelho e o que estava ligado, para comparar com e sem cada coisa. O Android não deixa um app ler
 * o consumo dos outros (o do ZLINK, por exemplo): o atraso do aparelho, o relógio do processador e a temperatura são o
 * que dá para ver de fora. Custa uma acordada por segundo e a leitura de alguns arquivos a cada 30 s.
 */
class PerfMonitor(
    context: Context,
    private val log: AlertLog,
    /** Lida na thread principal, uma vez por segundo: o que aparecer em qualquer instante da janela entra na linha. */
    private val situation: () -> PerfSituation,
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("rumo-medida")
    private var handler: Handler? = null

    // A janela em andamento (só a thread da medição mexe)
    private var place: String? = null
    private val on = LinkedHashSet<String>()
    private var startedAt = 0L
    private var cpuAt = 0L
    private var threads: Map<Int, ThreadTicks> = emptyMap()
    private var screenLateMs = 0L
    private var systemLateMs = 0L
    private var due = 0L

    private val tick = object : Runnable {
        override fun run() {
            val h = handler ?: return
            val now = SystemClock.uptimeMillis()
            // Quanto o aparelho demorou a acordar esta thread
            systemLateMs = max(systemLateMs, now - due)
            // Quanto a thread da tela do Rumo demorou a atender
            main.post {
                val late = SystemClock.uptimeMillis() - now
                val s = situation()
                h.post { sample(late, s) }
            }
            due = now + TICK_MS
            h.postAtTime(this, due)
        }
    }

    fun start() {
        if (handler != null) return
        thread.start()
        val h = Handler(thread.looper)
        handler = h
        log.add("medição ligada: cpu em % de um núcleo (o aparelho tem ${Runtime.getRuntime().availableProcessors()}), só do Rumo")
        h.post {
            restart()
            due = SystemClock.uptimeMillis()
            tick.run()
        }
    }

    fun stop() {
        handler = null
        thread.quitSafely()
    }

    /** Uma medida avulsa (quanto o rádio demorou a responder à aba de volume). */
    fun note(text: String) = log.add(text)

    private fun sample(late: Long, s: PerfSituation) {
        // Entrou ou saiu da tela: fecha a linha, para não misturar os dois
        if (place != null && s.place != place) {
            write()
            restart()
        }
        place = s.place
        on += s.on
        screenLateMs = max(screenLateMs, late)
        if (SystemClock.elapsedRealtime() - startedAt >= WINDOW_MS) {
            write()
            restart()
        }
    }

    private fun restart() {
        place = null
        on.clear()
        screenLateMs = 0
        systemLateMs = 0
        startedAt = SystemClock.elapsedRealtime()
        cpuAt = Process.getElapsedCpuTime()
        threads = readThreads()
    }

    private fun write() {
        val where = place ?: return
        val window = SystemClock.elapsedRealtime() - startedAt
        if (window < MIN_WINDOW_MS) return
        val cpu = (Process.getElapsedCpuTime() - cpuAt) * 100.0 / window
        val memory = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        val sample = PerfSample(
            place = where,
            on = on.toList(),
            seconds = window / 1000,
            cpuPercent = cpu,
            busiest = PerfStats.busiest(threads, readThreads(), window, Os.sysconf(OsConstants._SC_CLK_TCK)),
            memoryMb = Debug.getPss() / 1024,
            freeMb = memory.availMem / (1024 * 1024),
            lowMemory = memory.lowMemory,
            screenLateMs = screenLateMs,
            systemLateMs = systemLateMs,
            mhz = (0 until Runtime.getRuntime().availableProcessors())
                .mapNotNull { number("/sys/devices/system/cpu/cpu$it/cpufreq/scaling_cur_freq") }
                .maxOrNull()?.let { (it / 1000).toInt() },
            // Em alguns aparelhos o arquivo vem em milésimos de grau
            celsius = number("/sys/class/thermal/thermal_zone0/temp")
                ?.let { if (it > 1000) it / 1000 else it }?.takeIf { it in 1..150 }?.toInt(),
        )
        log.add(PerfStats.line(sample))
    }

    private fun readThreads(): Map<Int, ThreadTicks> {
        val out = HashMap<Int, ThreadTicks>()
        for (dir in File("/proc/self/task").listFiles().orEmpty()) {
            val id = dir.name.toIntOrNull() ?: continue
            val t = try {
                PerfStats.parseThread(File(dir, "stat").readText())
            } catch (e: Exception) {
                // A thread acabou no meio
                null
            } ?: continue
            out[id] = if (id == Process.myPid()) t.copy(name = "principal") else t
        }
        return out
    }

    /** Número de um arquivo do sistema; null se o aparelho não deixa ler. */
    private fun number(path: String): Long? = try {
        File(path).readText().trim().toLongOrNull()
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val TICK_MS = 1_000L
        const val WINDOW_MS = 30_000L
        const val MIN_WINDOW_MS = 5_000L
    }
}
