package app.rumo.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** A tela foi desenhada para o multimídia: 1280×720 dp (1 dp = 1 px a 160 dpi). */
const val DESIGN_WIDTH_DP = 1280f
const val DESIGN_HEIGHT_DP = 720f

/**
 * Celular: encolhe dp e sp para a tela do multimídia caber (um celular deitado tem uns 400 dp de altura, contra os 720 do
 * desenho). Fontes, espaçamentos e ícones diminuem na mesma proporção e o layout continua ocupando a largura toda (as
 * telas largas dos celulares só ganham espaço dos lados). Nunca aumenta: num tablet maior que o desenho fica como está.
 * O mapa (MapLibre) desenha com a densidade do aparelho, à parte.
 */
@Composable
fun DesignFit(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val native = LocalDensity.current
        val fit = minOf(constraints.maxWidth / DESIGN_WIDTH_DP, constraints.maxHeight / DESIGN_HEIGHT_DP)
        val scale = minOf(native.density, fit)
        CompositionLocalProvider(LocalDensity provides Density(scale, fontScale = 1f)) { content() }
    }
}
