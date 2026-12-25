package com.omnicore.emulator.ui.psp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omnicore.emulator.core.psp.PSPSmartProfile
import com.omnicore.emulator.settings.PSPSettings

/**
 * PSP settings outside the game (Alpha 9), in the same shape as the
 * N64/PS2 dialogs: changes save immediately to the existing
 * [PSPSettings] preferences (same keys as the old in-game dialogs)
 * and apply the next time a game starts. The in-game menu keeps only
 * session actions (pause, savestate, layout editing, meter, exit).
 */
@Composable
fun PSPSettingsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val smartProfile = remember { PSPSmartProfile.select(context) }
    var config by remember { mutableStateOf(PSPSettings.resolveConfig(context)) }
    var perfMeter by remember { mutableStateOf(PSPSettings.perfMeter(context)) }
    var opacity by remember { mutableIntStateOf(PSPSettings.controlOpacity(context)) }
    var size by remember { mutableIntStateOf(PSPSettings.controlSize(context)) }
    var deadzone by remember { mutableIntStateOf(PSPSettings.analogDeadzone(context)) }
    var sensitivity by remember { mutableIntStateOf(PSPSettings.analogSensitivity(context)) }
    var vibration by remember { mutableIntStateOf(PSPSettings.vibrationIntensity(context)) }
    var smartOpacity by remember { mutableStateOf(PSPSettings.smartOpacity(context)) }
    var floating by remember { mutableStateOf(PSPSettings.analogFloating(context)) }

    fun saveCustom(next: PSPSettings.Config) {
        PSPSettings.saveCustomConfig(context, next)
        config = PSPSettings.resolveConfig(context)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("PlayStation Portable", fontWeight = FontWeight.Black)
                Text(
                    "PPSSPP v2.0.2 • runtime isolado :psp • OpenGL ES",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    Text(
                        "As mudanças salvam na hora e valem na próxima abertura do jogo.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                item {
                    Text("Preset PSP", fontWeight = FontWeight.Bold)
                    Text(config.preset.subtitle, style = MaterialTheme.typography.bodySmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PSPSettings.GfxPreset.entries) { preset ->
                            FilterChip(
                                selected = config.preset == preset,
                                onClick = {
                                    if (preset != PSPSettings.GfxPreset.CUSTOM) {
                                        PSPSettings.saveGfxPreset(context, preset)
                                        config = PSPSettings.resolveConfig(context)
                                    }
                                },
                                label = { Text(preset.label) }
                            )
                        }
                    }
                    Text(
                        "Mexer em qualquer ajuste abaixo muda o preset para Personalizado.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                }

                item {
                    Text("Gráficos", fontWeight = FontWeight.Bold)
                    PSPChoiceRow(
                        title = "Resolução interna",
                        options = listOf("Automática", "1× (480×272)", "2× (960×544)"),
                        selected = config.resolutionMode
                    ) { saveCustom(config.copy(resolutionMode = it)) }
                    Text(
                        "Automática usa o perfil inteligente: ${smartProfile.summary}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    PSPChoiceRow(
                        title = "Filtragem de textura",
                        options = PSPSettings.TextureFiltering.entries.map { it.label },
                        selected = config.textureFiltering.ordinal
                    ) {
                        saveCustom(
                            config.copy(
                                textureFiltering = PSPSettings.TextureFiltering.entries[it]
                            )
                        )
                    }
                    val anisotropicValues = listOf(0, 2, 4, 8, 16)
                    PSPChoiceRow(
                        title = "Filtro anisotrópico (texturas em ângulo)",
                        options = listOf("Desligado", "2×", "4×", "8×", "16×"),
                        selected = anisotropicValues.indexOf(config.anisotropic)
                            .coerceAtLeast(0)
                    ) { saveCustom(config.copy(anisotropic = anisotropicValues[it])) }
                    PSPChoiceRow(
                        title = "Efeitos em resolução menor",
                        options = PSPSettings.LowerEffects.entries.map { it.label },
                        selected = config.lowerEffects.ordinal
                    ) {
                        saveCustom(
                            config.copy(lowerEffects = PSPSettings.LowerEffects.entries[it])
                        )
                    }
                    PSPToggle(
                        "Filtragem 2D inteligente",
                        "Suaviza sprites e interfaces sem borrar o 3D.",
                        config.smart2dFiltering
                    ) { saveCustom(config.copy(smart2dFiltering = it)) }
                    PSPToggle(
                        "Pular efeitos de buffer",
                        "Mais rápido; alguns jogos podem não desenhar certos efeitos.",
                        config.skipBufferEffects
                    ) { saveCustom(config.copy(skipBufferEffects = it)) }
                    PSPToggle(
                        "Pular leituras da GPU",
                        "Mais rápido; alguns jogos precisam delas.",
                        config.skipGpuReadbacks
                    ) { saveCustom(config.copy(skipGpuReadbacks = it)) }
                }

                item {
                    Text("Desempenho e sistema", fontWeight = FontWeight.Bold)
                    PSPChoiceRow(
                        title = "Temporização de leitura",
                        options = PSPSettings.IoTiming.entries.map { it.label },
                        selected = config.ioTiming.ordinal
                    ) {
                        saveCustom(config.copy(ioTiming = PSPSettings.IoTiming.entries[it]))
                    }
                    PSPChoiceRow(
                        title = "Buffer de comandos gráficos",
                        options = listOf("Sem buffer", "Até 1 quadro", "Até 2 quadros"),
                        selected = config.inflightFrames
                    ) { saveCustom(config.copy(inflightFrames = it)) }
                    PSPToggle(
                        "Memória rápida",
                        "Desligue se algum jogo travar.",
                        config.fastMemory
                    ) { saveCustom(config.copy(fastMemory = it)) }
                    PSPToggle(
                        "Cache do ISO inteiro na RAM",
                        "Usa muita memória; só para aparelhos com RAM sobrando.",
                        config.cacheIsoInRam
                    ) { saveCustom(config.copy(cacheIsoInRam = it)) }
                    PSPToggle(
                        "Duplicar quadros até 60 Hz",
                        "Suaviza jogos de 30 FPS.",
                        config.frameDuplication
                    ) { saveCustom(config.copy(frameDuplication = it)) }
                    PSPToggle(
                        "Temporização de baixa latência",
                        "Menos atraso de comando, um pouco mais de CPU.",
                        config.lowLatencyTiming
                    ) { saveCustom(config.copy(lowLatencyTiming = it)) }
                    PSPToggle(
                        "Medidor de desempenho na tela",
                        "FPS real, tempo de quadro e quedas durante o jogo.",
                        perfMeter
                    ) {
                        perfMeter = it
                        PSPSettings.savePerfMeter(context, it)
                    }
                }

                item {
                    Text("Controles touch", fontWeight = FontWeight.Bold)
                    PSPPercentRow("Opacidade geral", opacity, 20, 100, 4) {
                        opacity = it
                        PSPSettings.saveControlOpacity(context, it)
                    }
                    PSPPercentRow("Tamanho geral", size, 70, 140, 5) {
                        size = it
                        PSPSettings.saveControlSize(context, it)
                    }
                    PSPPercentRow("Zona morta do analógico", deadzone, 0, 40, 2) {
                        deadzone = it
                        PSPSettings.saveAnalogDeadzone(context, it)
                    }
                    PSPPercentRow("Sensibilidade do analógico", sensitivity, 50, 200, 10) {
                        sensitivity = it
                        PSPSettings.saveAnalogSensitivity(context, it)
                    }
                    PSPPercentRow("Vibração ao tocar", vibration, 0, 100, 10) {
                        vibration = it
                        PSPSettings.saveVibrationIntensity(context, it)
                    }
                    PSPToggle(
                        "Opacidade inteligente",
                        "Controles mais discretos quando não estão sendo usados.",
                        smartOpacity
                    ) {
                        smartOpacity = it
                        PSPSettings.saveSmartOpacity(context, it)
                    }
                    PSPToggle(
                        "Analógico flutuante",
                        "Nasce onde o polegar toca e segue o dedo. Desligado = fixo na posição do layout.",
                        floating
                    ) {
                        floating = it
                        PSPSettings.saveAnalogFloating(context, it)
                    }
                    Text(
                        "Para mover, redimensionar ou ocultar cada botão: dentro do jogo, " +
                            "menu ⋮ → Editar layout dos controles.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Fechar") }
        }
    )
}

@Composable
private fun PSPChoiceRow(
    title: String,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(options.indices.toList()) { index ->
                FilterChip(
                    selected = selected == index,
                    onClick = { onSelect(index) },
                    label = { Text(options[index]) }
                )
            }
        }
    }
}

@Composable
private fun PSPPercentRow(
    title: String,
    value: Int,
    min: Int,
    max: Int,
    step: Int,
    onChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        AssistChip(
            onClick = { onChange((value - step).coerceAtLeast(min)) },
            label = { Text("−") }
        )
        Text("$value%")
        AssistChip(
            onClick = { onChange((value + step).coerceAtMost(max)) },
            label = { Text("+") }
        )
    }
}

@Composable
private fun PSPToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
