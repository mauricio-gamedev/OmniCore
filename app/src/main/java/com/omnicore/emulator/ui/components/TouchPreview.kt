package com.omnicore.emulator.ui.components

import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.omnicore.emulator.ui.theme.OmniTextFaint
import com.omnicore.emulator.ui.theme.OmniTextSoft

/**
 * Alpha 11 live touch-controls preview: hosts the real in-game overlay
 * view of a core inside a 16:9 landscape frame, so size/opacity/preset
 * changes reflect immediately and, in edit mode, controls can be
 * dragged to position outside the game. The overlay itself persists
 * positions/scales through the same preferences it uses in game —
 * no new storage keys.
 *
 * [refreshKey] recreates the overlay when the underlying config
 * object changes (cores whose overlay takes an immutable config);
 * [update] reapplies live values on every recomposition (cores with
 * an apply-settings entry point).
 */
@Composable
fun TouchControlsPreview(
    accent: Color,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    refreshKey: Any?,
    factory: (Context) -> View,
    update: (View) -> Unit = {}
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Prévia dos controles",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !editing,
                    onClick = { onEditingChange(false) },
                    label = { Text("Prévia") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = accent.copy(alpha = 0.24f),
                        selectedLabelColor = accent
                    )
                )
                FilterChip(
                    selected = editing,
                    onClick = { onEditingChange(true) },
                    label = { Text("Editar posição") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = accent.copy(alpha = 0.24f),
                        selectedLabelColor = accent
                    )
                )
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(20.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF141824), Color(0xFF05070C))
                    )
                )
                .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
        ) {
            Text(
                "16:9",
                color = OmniTextFaint,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.Center)
            )
            key(refreshKey) {
                AndroidView(
                    factory = factory,
                    update = update,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Text(
            if (editing) {
                "Arraste cada controle para a posição desejada — salva na hora, " +
                    "no mesmo layout usado dentro do jogo. A página não rola " +
                    "enquanto você edita; toque em Prévia para voltar."
            } else {
                "Como os controles aparecem no jogo. Tamanho, opacidade e " +
                    "preset refletem aqui em tempo real."
            },
            color = OmniTextSoft,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
