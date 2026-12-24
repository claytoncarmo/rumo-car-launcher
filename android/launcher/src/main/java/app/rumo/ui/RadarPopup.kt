package app.rumo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.rumo.core.Radar
import kotlinx.coroutines.delay

/** O radar tocado no mapa e se ele está desativado. */
class RadarChoice(val radar: Radar, val disabled: Boolean)

/**
 * Radar tocado no mapa (ou no aviso de radar à frente): dizer que ele não existe ou ativá-lo de novo. Vale também
 * andando, que é quando se nota que o radar não está lá: dois botões grandes, e fecha sozinho.
 */
@Composable
fun RadarPopup(s: HomeState, a: HomeActions) {
    val p = LocalPalette.current
    val choice = s.radarChoice ?: return
    val r = choice.radar
    LaunchedEffect(choice) {
        delay(CLOSE_MS)
        s.radarChoice = null
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { s.radarChoice = null },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().widthIn(max = 600.dp).card(p).swallowTouches().padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Txt(kindName(r.kind) + if (r.limit > 0) " · ${r.limit} km/h" else "", 30, weight = FontWeight.SemiBold)
                Txt(
                    if (choice.disabled) "Desativado: aparece no mapa, mas não avisa."
                    else "Se ele não existe, desative: continua no mapa, sem aviso, bipes nem balão.",
                    20, color = p.text2, maxLines = 3,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton(if (choice.disabled) "Ativar de novo" else "Não existe", primary = true, Modifier.weight(1f)) {
                    a.setRadarDisabled(r, !choice.disabled)
                }
                BigButton("Fechar", primary = false, Modifier.weight(1f)) { s.radarChoice = null }
            }
        }
    }
}

@Composable
private fun BigButton(text: String, primary: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(
        modifier.height(88.dp).clip(RoundedCornerShape(24.dp)).background(if (primary) p.accent else p.surface2).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Txt(text, 24, color = if (primary) p.onAccent else p.text, weight = FontWeight.SemiBold)
    }
}

private const val CLOSE_MS = 15_000L
