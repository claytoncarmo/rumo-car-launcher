package app.rumo.core

import org.junit.Assert.assertEquals
import org.junit.Test

class BubblePlaceTest {
    @Test
    fun placeSurvivesAnotherScreenSize() {
        // Arrastado para a borda direita, no meio da altura, com a tela deitada
        val x = BubblePlace.toFraction(1000, 1000)
        val y = BubblePlace.toFraction(300, 600)
        // Em pé: continua na borda direita e no meio
        assertEquals(500, BubblePlace.toPx(x, 500))
        assertEquals(600, BubblePlace.toPx(y, 1200))
    }

    @Test
    fun neverLeavesTheScreen() {
        assertEquals(0, BubblePlace.toPx(-0.5f, 1000))
        assertEquals(1000, BubblePlace.toPx(3f, 1000))
        assertEquals(0, BubblePlace.toPx(0.5f, -20))
        assertEquals(1f, BubblePlace.toFraction(2000, 1000), 0f)
        assertEquals(0f, BubblePlace.toFraction(50, 0), 0f)
    }
}
