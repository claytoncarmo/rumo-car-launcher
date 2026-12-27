package app.rumo.core

/**
 * A velocidade do carro, enquanto o scanner vem lendo; null quando vale a do GPS. As duas diferem alguns km/h (o GPS
 * vem atrasado), e trocar de uma para a outra a cada atraso do scanner fazia o número pular. Por isso a do carro
 * aguenta um buraco de [HOLD_MS] e, depois de dar lugar à do GPS, só volta com duas leituras seguidas. Os tempos são
 * em ms de um relógio que só anda para a frente.
 */
class CarSpeedHold {
    private var speed = 0
    private var readAt: Long? = null
    private var steady = false

    /** Uma leitura nova do velocímetro (não a repetição da anterior). */
    fun onReading(speedKmh: Int, nowMs: Long) {
        val last = readAt
        // A primeira de todas vale na hora: não há com o que alternar
        steady = last == null || nowMs - last < HOLD_MS
        speed = speedKmh
        readAt = nowMs
    }

    fun current(nowMs: Long): Int? {
        val at = readAt ?: return null
        return speed.takeIf { steady && nowMs - at < HOLD_MS }
    }

    companion object {
        /** Sem leitura por este tempo, vale a do GPS. */
        const val HOLD_MS = 5_000L
    }
}
