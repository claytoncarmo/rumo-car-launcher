package app.rumo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PerfStatsTest {
    @Test
    fun readsThreadNameAndTicks() {
        val line = "812 (Binder:812 (2) x) S 1 812 0 0 -1 4194624 100 0 0 0 250 50 0 0 20 0 1 0 5000 0 0"
        assertEquals(ThreadTicks("Binder:812 (2) x", 300), PerfStats.parseThread(line))
        assertNull(PerfStats.parseThread("sem parênteses"))
        assertNull(PerfStats.parseThread("1 (x) S 1 2"))
    }

    @Test
    fun sumsThreadsByNameAndOrdersByUse() {
        val before = mapOf(1 to ThreadTicks("principal", 100), 2 to ThreadTicks("pool", 10))
        val after = mapOf(
            1 to ThreadTicks("principal", 400),
            2 to ThreadTicks("pool", 70),
            3 to ThreadTicks("pool", 30),
            4 to ThreadTicks("parada", 0),
        )
        // 30 s com 100 tiques por segundo: 300 tiques são 10 % de um núcleo
        val busiest = PerfStats.busiest(before, after, 30_000, 100)
        assertEquals(listOf("principal", "pool"), busiest.map { it.first })
        assertEquals(10.0, busiest[0].second, 0.001)
        assertEquals(3.0, busiest[1].second, 0.001)
    }

    @Test
    fun writesTheLine() {
        val s = PerfSample("fora da tela", listOf("balão", "volume"), 30, 3.14, listOf("principal" to 1.0), 182, 1650, false, 35, 8, 1200, null)
        assertEquals(
            "fora da tela [balão, volume] 30 s · cpu 3,1% (principal 1,0) · memória 182 MB, livre 1650 MB · " +
                "atraso máx.: tela 35 ms, sistema 8 ms · 1200 MHz",
            PerfStats.line(s),
        )
    }
}
