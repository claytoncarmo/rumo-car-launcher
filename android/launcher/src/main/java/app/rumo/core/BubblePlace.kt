package app.rumo.core

import kotlin.math.roundToInt

/**
 * Lugar do balão de radar na tela, guardado como fração (0 a 1) do espaço livre em cada direção: vale para qualquer
 * tamanho de tela, deitada ou em pé, e nunca deixa o balão para fora.
 */
object BubblePlace {
    /** Em cima, no meio. */
    const val DEFAULT_X = 0.5f
    const val DEFAULT_Y = 0.08f

    fun toPx(fraction: Float, free: Int): Int = (fraction.coerceIn(0f, 1f) * free.coerceAtLeast(0)).roundToInt()

    fun toFraction(px: Int, free: Int): Float = if (free <= 0) 0f else (px.toFloat() / free).coerceIn(0f, 1f)
}
