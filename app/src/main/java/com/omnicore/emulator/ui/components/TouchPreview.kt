package com.omnicore.emulator.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omnicore.emulator.ui.theme.OmniTextSoft
import com.omnicore.emulator.ui.touch.TouchEditorActivity

/**
 * Clean fullscreen touch-controls editor launcher (Alpha 15).
 * Launches the fullscreen landscape editor with crash-safe diagnostics.
 */
@Composable
fun TouchControlsPreview(
    accent: Color,
    onEditFullscreen: () -> Unit
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                try {
                    onEditFullscreen()
                } catch (t: Throwable) {
                    TouchEditorActivity.recordAndShowError(context, null, t)
                }
            },
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = accent,
                contentColor = Color(0xFF101018)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Text(
                "Editar controles na tela",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            "Abre em paisagem para ajustar o layout dos controles.",
            color = OmniTextSoft,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
