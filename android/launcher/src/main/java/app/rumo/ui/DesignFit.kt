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
 * Altura que o celular tenta fazer caber (menor que a do desenho, de 720 dp): a tela do multimídia tem folga nos
 * cartões, então dá para ampliar um pouco (720/620 ≈ 16 %) sem estourar. As telas rolam se faltar espaço.
 */
const val PHONE_FIT_HEIGHT_DP = 620f

/** Em pé, o que tem de caber é a largura: o layout vertical é desenhado para uns 600 dp de largura. */
const val PHONE_FIT_WIDTH_PORTRAIT_DP = 600f

/**
 * Celular: encolhe dp e sp para a tela do multimídia caber (um celular deitado tem uns 400 dp de altura, contra os
 * 720 do desenho; o alvo é [PHONE_FIT_HEIGHT_DP], um pouco abaixo, para as coisas ficarem maiores). Fontes,
 * espaçamentos e ícones mudam na mesma proporção e o layout continua ocupando a largura toda (as telas largas dos
 * celulares só ganham espaço dos lados). Nunca passa da densidade do aparelho. O mapa (MapLibre) desenha com a
 * densidade do aparelho, à parte.
 */
@Composable
fun DesignFit(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val native = LocalDensity.current
        val portrait = constraints.maxWidth < constraints.maxHeight
        val fit = if (portrait) {
            constraints.maxWidth / PHONE_FIT_WIDTH_PORTRAIT_DP
        } else {
            minOf(constraints.maxWidth / DESIGN_WIDTH_DP, constraints.maxHeight / PHONE_FIT_HEIGHT_DP)
        }
        val scale = minOf(native.density, fit)
        CompositionLocalProvider(LocalDensity provides Density(scale, fontScale = 1f)) { content() }
    }
}
