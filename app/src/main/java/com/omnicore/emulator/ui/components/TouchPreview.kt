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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.omnicore.emulator.ui.theme.OmniTextFaint
import com.omnicore.emulator.ui.theme.OmniTextSoft

/**
 * Read-only touch-controls preview (Alpha 11) with the Alpha 12
 * fullscreen landscape editor as the editing entry point: editing
 * inside this small frame made buttons render at about half their
 * in-game size, so dragging now happens on a real landscape page.
 * The preview itself absorbs touches so it never reaches a native
 * bridge from the settings process.
 */
@Composable
fun TouchControlsPreview(
    accent: Color,
    refreshKey: Any?,
    refreshTrigger: Int = 0,
    factory: (Context) -> View,
    update: (View) -> Unit = {},
    onEditFullscreen: () -> Unit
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
            Button(
                onClick = onEditFullscreen,
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent, contentColor = Color(0xFF101018)
                )
            ) { Text("Editar em tela cheia", fontWeight = FontWeight.Bold) }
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
            key(refreshKey, refreshTrigger) {
                AndroidView(
                    factory = factory,
                    update = update,
                    modifier = Modifier.fillMaxSize()
                )
            }
            // Read-only: swallow touches before they reach the overlay.
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    }
            )
        }
        Text(
            "Como os controles aparecem no jogo. Tamanho, opacidade e " +
                "preset refletem aqui; para arrastar posição, abra o " +
                "editor em tela cheia (paisagem, igual ao jogo).",
            color = OmniTextSoft,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
