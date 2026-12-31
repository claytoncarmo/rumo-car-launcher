package app.rumo.core

/** Tempo de processador de uma thread do Rumo: o nome e os tiques gastos desde que nasceu. */
data class ThreadTicks(val name: String, val ticks: Long)

/** Uma janela medida (ver `device/PerfMonitor`). Percentuais de um núcleo, só do Rumo. */
data class PerfSample(
    val place: String,
    val on: Collection<String>,
    val seconds: Long,
    val cpuPercent: Double,
    val busiest: List<Pair<String, Double>>,
    val memoryMb: Long,
    val freeMb: Long,
    val lowMemory: Boolean,
    val screenLateMs: Long,
    val systemLateMs: Long,
    val mhz: Int?,
    val celsius: Int?,
)

object PerfStats {
    /**
     * Linha de `/proc/self/task/<id>/stat`: o nome vem entre parênteses (e pode ter espaços e parênteses), e os tempos
     * de usuário e de sistema são o 14º e o 15º campos.
     */
    fun parseThread(line: String): ThreadTicks? {
        val open = line.indexOf('(')
        val close = line.lastIndexOf(')')
        if (open < 0 || close <= open) return null
        // Depois do nome: estado (3º campo) em diante
        val rest = line.substring(close + 1).trim().split(' ')
        val user = rest.getOrNull(11)?.toLongOrNull() ?: return null
        val system = rest.getOrNull(12)?.toLongOrNull() ?: return null
        return ThreadTicks(line.substring(open + 1, close), user + system)
    }

    /** As threads que mais gastaram na janela, somando as de mesmo nome; abaixo de [MIN_PERCENT] não entra. */
    fun busiest(
        before: Map<Int, ThreadTicks>,
        after: Map<Int, ThreadTicks>,
        windowMs: Long,
        ticksPerSecond: Long,
        count: Int = 3,
    ): List<Pair<String, Double>> {
        if (windowMs <= 0 || ticksPerSecond <= 0) return emptyList()
        val spent = HashMap<String, Long>()
        for ((id, t) in after) {
            val delta = t.ticks - (before[id]?.ticks ?: 0)
            if (delta > 0) spent[t.name] = (spent[t.name] ?: 0) + delta
        }
        return spent.map { (name, ticks) -> name to ticks * 100_000.0 / ticksPerSecond / windowMs }
            .filter { it.second >= MIN_PERCENT }
            .sortedByDescending { it.second }
            .take(count)
    }

    fun line(s: PerfSample): String {
        fun percent(v: Double) = String.format(PT_BR, "%.1f", v)
        val threads = if (s.busiest.isEmpty()) "" else s.busiest.joinToString(" · ", " (", ")") { "${it.first} ${percent(it.second)}" }
        return listOfNotNull(
            "${s.place} [${s.on.joinToString(", ").ifEmpty { "nada ligado" }}] ${s.seconds} s",
            "cpu ${percent(s.cpuPercent)}%$threads",
            "memória ${s.memoryMb} MB, livre ${s.freeMb} MB" + if (s.lowMemory) " (POUCA)" else "",
            "atraso máx.: tela ${s.screenLateMs} ms, sistema ${s.systemLateMs} ms",
            s.mhz?.let { "$it MHz" },
            s.celsius?.let { "$it °C" },
        ).joinToString(" · ")
    }

    private const val MIN_PERCENT = 0.1
}
