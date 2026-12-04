package app.rumo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/** Celular em pé (só na versão de celular): o menu desce para a base e o que ficava lado a lado fica um sobre o outro. */
val LocalPortrait = compositionLocalOf { false }

/**
 * Dois painéis: lado a lado no multimídia e no celular deitado; um sobre o outro no celular em pé. Cada painel recebe o
 * [Modifier] com o peso e o preenchimento certos para a orientação ([portraitWeights] ajusta a divisão em pé).
 */
@Composable
internal fun TwoPanes(
    modifier: Modifier,
    gap: Dp,
    firstWeight: Float,
    secondWeight: Float,
    portraitWeights: Pair<Float, Float> = firstWeight to secondWeight,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    if (LocalPortrait.current) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
            first(Modifier.weight(portraitWeights.first).fillMaxWidth())
            second(Modifier.weight(portraitWeights.second).fillMaxWidth())
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap)) {
            first(Modifier.weight(firstWeight).fillMaxHeight())
            second(Modifier.weight(secondWeight).fillMaxHeight())
        }
    }
}
