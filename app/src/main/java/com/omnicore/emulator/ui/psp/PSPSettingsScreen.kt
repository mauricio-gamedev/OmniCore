package com.omnicore.emulator.ui.psp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.omnicore.emulator.core.psp.PSPSmartProfile
import com.omnicore.emulator.model.ConsoleSystem
import com.omnicore.emulator.settings.PSPSettings
import com.omnicore.emulator.ui.components.ChoiceRow
import com.omnicore.emulator.ui.components.PercentSlider
import com.omnicore.emulator.ui.components.SectionNote
import com.omnicore.emulator.ui.components.SettingsPage
import com.omnicore.emulator.ui.components.SettingsSection
import com.omnicore.emulator.ui.components.SystemSettingsTabs
import com.omnicore.emulator.emulation.PSPGamepadOverlayView
import com.omnicore.emulator.ui.components.ToggleRow
import com.omnicore.emulator.ui.components.TouchControlsPreview
import com.omnicore.emulator.ui.touch.TouchEditorActivity
import com.omnicore.emulator.ui.theme.systemAccent

/**
 * PSP settings outside the game (Alpha 9), in the same shape as the
 * N64/PS2 dialogs: changes save immediately to the existing
 * [PSPSettings] preferences (same keys as the old in-game dialogs)
 * and apply the next time a game starts. The in-game menu keeps only
 * session actions (pause, savestate, layout editing, meter, exit).
 */
@Composable
fun PSPSettingsScreen(onBack: () -> Unit) {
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
    var selectedTab by remember { mutableIntStateOf(0) }
    var previewRefresh by remember { mutableIntStateOf(0) }

    fun saveCustom(next: PSPSettings.Config) {
        PSPSettings.saveCustomConfig(context, next)
        config = PSPSettings.resolveConfig(context)
    }

    val accent = systemAccent(ConsoleSystem.PSP)
    val touchEditor = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        opacity = PSPSettings.controlOpacity(context)
        size = PSPSettings.controlSize(context)
        previewRefresh++
    }

    SettingsPage(
        title = "PlayStation Portable",
        subtitle = "PPSSPP v2.0.2 • runtime isolado :psp • OpenGL ES",
        accent = accent,
        badge = "PSP",
        onBack = onBack,
        tabs = SystemSettingsTabs,
        selectedTab = selectedTab,
        onTabSelected = { selectedTab = it },
    ) {
        when (selectedTab) {
            0 -> {
                item {
                    SectionNote("As mudanças salvam na hora e valem na próxima abertura do jogo.")
                }

                item {
                    SettingsSection("Preset", accent) {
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
                }
            }

            1 -> {
                item {
                    SettingsSection("Gráficos", accent) {
                    ChoiceRow(
                        title = "Resolução interna",
                        options = listOf("Automática", "1× (480×272)", "2× (960×544)"),
                        selected = config.resolutionMode,
                        accent = accent
                    ) { saveCustom(config.copy(resolutionMode = it)) }
                    Text(
                        "Automática usa o perfil inteligente: ${smartProfile.summary}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    ChoiceRow(
                        title = "Filtragem de textura",
                        options = PSPSettings.TextureFiltering.entries.map { it.label },
                        selected = config.textureFiltering.ordinal,
                        accent = accent
                    ) {
                        saveCustom(
                            config.copy(
                                textureFiltering = PSPSettings.TextureFiltering.entries[it]
                            )
                        )
                    }
                    val anisotropicValues = listOf(0, 2, 4, 8, 16)
                    ChoiceRow(
                        title = "Filtro anisotrópico (texturas em ângulo)",
                        options = listOf("Desligado", "2×", "4×", "8×", "16×"),
                        selected = anisotropicValues.indexOf(config.anisotropic)
                            .coerceAtLeast(0),
                        accent = accent
                    ) { saveCustom(config.copy(anisotropic = anisotropicValues[it])) }
                    ChoiceRow(
                        title = "Efeitos em resolução menor",
                        options = PSPSettings.LowerEffects.entries.map { it.label },
                        selected = config.lowerEffects.ordinal,
                        accent = accent
                    ) {
                        saveCustom(
                            config.copy(lowerEffects = PSPSettings.LowerEffects.entries[it])
                        )
                    }
                    ToggleRow(
                        "Filtragem 2D inteligente",
                        "Suaviza sprites e interfaces sem borrar o 3D.",
                        config.smart2dFiltering,
                        accent = accent
                    ) { saveCustom(config.copy(smart2dFiltering = it)) }
                    ToggleRow(
                        "Pular efeitos de buffer",
                        "Mais rápido; alguns jogos podem não desenhar certos efeitos.",
                        config.skipBufferEffects,
                        accent = accent
                    ) { saveCustom(config.copy(skipBufferEffects = it)) }
                    ToggleRow(
                        "Pular leituras da GPU",
                        "Mais rápido; alguns jogos precisam delas.",
                        config.skipGpuReadbacks,
                        accent = accent
                    ) { saveCustom(config.copy(skipGpuReadbacks = it)) }
                    }
                }
            }

            2 -> {
                item {
                    SettingsSection("Sistema e desempenho", accent) {
                    ChoiceRow(
                        title = "Temporização de leitura",
                        options = PSPSettings.IoTiming.entries.map { it.label },
                        selected = config.ioTiming.ordinal,
                        accent = accent
                    ) {
                        saveCustom(config.copy(ioTiming = PSPSettings.IoTiming.entries[it]))
                    }
                    ChoiceRow(
                        title = "Buffer de comandos gráficos",
                        options = listOf("Sem buffer", "Até 1 quadro", "Até 2 quadros"),
                        selected = config.inflightFrames,
                        accent = accent
                    ) { saveCustom(config.copy(inflightFrames = it)) }
                    ToggleRow(
                        "Memória rápida",
                        "Desligue se algum jogo travar.",
                        config.fastMemory,
                        accent = accent
                    ) { saveCustom(config.copy(fastMemory = it)) }
                    ToggleRow(
                        "Cache do ISO inteiro na RAM",
                        "Usa muita memória; só para aparelhos com RAM sobrando.",
                        config.cacheIsoInRam,
                        accent = accent
                    ) { saveCustom(config.copy(cacheIsoInRam = it)) }
                    ToggleRow(
                        "Duplicar quadros até 60 Hz",
                        "Suaviza jogos de 30 FPS.",
                        config.frameDuplication,
                        accent = accent
                    ) { saveCustom(config.copy(frameDuplication = it)) }
                    ToggleRow(
                        "Temporização de baixa latência",
                        "Menos atraso de comando, um pouco mais de CPU.",
                        config.lowLatencyTiming,
                        accent = accent
                    ) { saveCustom(config.copy(lowLatencyTiming = it)) }
                    ToggleRow(
                        "Medidor de desempenho na tela",
                        "FPS real, tempo de quadro e quedas durante o jogo.",
                        perfMeter,
                        accent = accent
                    ) {
                        perfMeter = it
                        PSPSettings.savePerfMeter(context, it)
                    }
                    }
                }
            }

            else -> {
                item {
                    SettingsSection("Controles touch", accent) {
                    TouchControlsPreview(
                        accent = accent,
                        refreshKey = floating,
                        refreshTrigger = previewRefresh,
                        factory = { ctx -> PSPGamepadOverlayView(ctx, previewMode = true) },
                        update = { view ->
                            (view as PSPGamepadOverlayView)
                                .applyControlSettings(opacity, size, smartOpacity)
                        },
                        onEditFullscreen = {
                            touchEditor.launch(
                                TouchEditorActivity.intent(context, ConsoleSystem.PSP)
                            )
                        }
                    )
                    PercentSlider("Opacidade geral", opacity, 20, 100, 4, accent) {
                        opacity = it
                        PSPSettings.saveControlOpacity(context, it)
                    }
                    PercentSlider("Tamanho geral", size, 70, 140, 5, accent) {
                        size = it
                        PSPSettings.saveControlSize(context, it)
                    }
                    PercentSlider("Zona morta do analógico", deadzone, 0, 40, 2, accent) {
                        deadzone = it
                        PSPSettings.saveAnalogDeadzone(context, it)
                    }
                    PercentSlider("Sensibilidade do analógico", sensitivity, 50, 200, 10, accent) {
                        sensitivity = it
                        PSPSettings.saveAnalogSensitivity(context, it)
                    }
                    PercentSlider("Vibração ao tocar", vibration, 0, 100, 10, accent) {
                        vibration = it
                        PSPSettings.saveVibrationIntensity(context, it)
                    }
                    ToggleRow(
                        "Opacidade inteligente",
                        "Controles mais discretos quando não estão sendo usados.",
                        smartOpacity,
                        accent = accent
                    ) {
                        smartOpacity = it
                        PSPSettings.saveSmartOpacity(context, it)
                    }
                    ToggleRow(
                        "Analógico flutuante",
                        "Nasce onde o polegar toca e segue o dedo. Desligado = fixo na posição do layout.",
                        floating,
                        accent = accent
                    ) {
                        floating = it
                        PSPSettings.saveAnalogFloating(context, it)
                    }
                    Text(
                        "Arraste os controles na prévia acima (Editar posição). " +
                            "Redimensionar/ocultar cada botão continua no menu ⋮ dentro do jogo.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 5.dp)
                    )
                    }
                }
            }
        }
    }
}
