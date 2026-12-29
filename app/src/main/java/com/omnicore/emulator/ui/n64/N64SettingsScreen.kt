package com.omnicore.emulator.ui.n64

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omnicore.emulator.core.n64.N64NativeBridge
import com.omnicore.emulator.settings.N64InputSettings
import com.omnicore.emulator.settings.N64PerformanceProfile
import com.omnicore.emulator.settings.N64Settings
import com.omnicore.emulator.model.ConsoleSystem
import com.omnicore.emulator.ui.components.SectionNote
import com.omnicore.emulator.ui.components.SettingsPage
import com.omnicore.emulator.ui.components.SettingsSection
import com.omnicore.emulator.ui.components.SystemSettingsTabs
import com.omnicore.emulator.emulation.N64GamepadOverlayView
import com.omnicore.emulator.ui.components.PercentSlider
import com.omnicore.emulator.ui.components.ToggleRow
import com.omnicore.emulator.ui.components.TouchControlsPreview
import com.omnicore.emulator.ui.touch.TouchEditorActivity
import com.omnicore.emulator.ui.theme.systemAccent

@Composable
fun N64SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val device = remember { N64PerformanceProfile.detect(context) }
    var config by remember { mutableStateOf(N64Settings.resolve(context)) }
    var input by remember { mutableStateOf(N64InputSettings.resolve(context)) }
    var showFps by remember {
        mutableStateOf(
            context.getSharedPreferences("n64_hud_prefs", Context.MODE_PRIVATE)
                .getBoolean("show_fps", false)
        )
    }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var previewRefresh by remember { mutableIntStateOf(0) }

    fun refreshCore() { config = N64Settings.resolve(context) }
    fun saveCore(next: N64Settings.Config) {
        N64Settings.saveCustom(context, next)
        refreshCore()
    }
    fun saveInput(next: N64InputSettings.Config) {
        N64InputSettings.save(context, next)
        input = N64InputSettings.resolve(context)
    }

    val accent = systemAccent(ConsoleSystem.NINTENDO_64)
    val touchEditor = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        input = N64InputSettings.resolve(context)
        previewRefresh++
    }

    SettingsPage(
        title = "Nintendo 64",
        subtitle = "Mupen64Plus-Next • configuração isolada",
        accent = accent,
        badge = "N64",
        onBack = onBack,
        tabs = SystemSettingsTabs,
        selectedTab = selectedTab,
        onTabSelected = { selectedTab = it },
    ) {
        when (selectedTab) {
            0 -> {
                item {
                    SettingsSection("Extras · Aparelho", accent) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(device.label, fontWeight = FontWeight.Bold)
                            Text(N64NativeBridge.runtimeInfo(), style = MaterialTheme.typography.bodySmall)
                        }
                        AssistChip(onClick = {}, label = { Text(if (N64NativeBridge.hasCore()) "CORE OK" else "CORE PENDENTE") })
                    }
                    }
                }
                item {
                    SettingsSection("Preset", accent) {
                    Text(config.preset.subtitle, style = MaterialTheme.typography.bodySmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(N64Settings.Preset.entries.filter { it != N64Settings.Preset.CUSTOM }) { preset ->
                            FilterChip(
                                selected = config.preset == preset,
                                onClick = { N64Settings.savePreset(context, preset); refreshCore() },
                                label = { Text(preset.label) }
                            )
                        }
                    }
                    }
                }
                item {
                    SettingsSection("Extras", accent) {
                    SectionNote(
                        "Essas opções pertencem somente ao Nintendo 64. Nenhuma configuração do PlayStation é alterada aqui.",
                    )
                    }
                }
            }
            1 -> {
                item {
                    SettingsSection("Gráficos · Resolução interna", accent) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(N64Settings.InternalResolution.entries) { mode ->
                            FilterChip(
                                selected = config.internalResolution == mode,
                                onClick = { saveCore(config.copy(internalResolution = mode)) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    if (device.tier == N64PerformanceProfile.Tier.LOW) {
                        Text("Hardware limitado permanece em resolução nativa para proteger FPS e áudio.", style = MaterialTheme.typography.bodySmall)
                    }
                    }
                }
                item {
                    SettingsSection("Gráficos · Formato da imagem", accent) {
                    Text("Formato da imagem é independente do preset de desempenho. Widescreen ajustado usa o hack do próprio GLideN64.", style = MaterialTheme.typography.bodySmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(N64Settings.AspectRatio.entries) { mode ->
                            FilterChip(
                                selected = config.aspectRatio == mode,
                                onClick = { N64Settings.saveAspectRatio(context, mode); refreshCore() },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    }
                }
                item {
                    SettingsSection("Gráficos · Compatibilidade", accent) {
                    ToggleRow(
                        title = "Framebuffer emulation",
                        subtitle = if (config.aspectRatio.wide) {
                            "Protegido no widescreen para evitar menus/efeitos quebrados e manter o aspect ratio."
                        } else {
                            "Compatibilidade de efeitos e menus. Desligar é uma troca explícita por desempenho."
                        },
                        checked = config.framebufferEmulation,
                        enabled = !config.aspectRatio.wide,
                        accent = accent
                    ) { saveCore(config.copy(framebufferEmulation = it)) }
                    Text(
                        "RSP HLE, Expansion Pak automático e renderer GL single-thread permanecem protegidos nesta fase para evitar regressões de compatibilidade.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    }
                }
            }
            2 -> {
                item {
                    SettingsSection("Sistema · CPU", accent) {
                    Text("Dynarec é o caminho recomendado para gameplay. Cached Interpreter fica disponível para diagnóstico/compatibilidade.", style = MaterialTheme.typography.bodySmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(N64Settings.CpuMode.entries) { mode ->
                            FilterChip(
                                selected = config.cpuMode == mode,
                                onClick = { saveCore(config.copy(cpuMode = mode)) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    ToggleRow(
                        title = "Mostrar FPS",
                        subtitle = "Exibe apenas o FPS atual durante o jogo.",
                        checked = showFps,
                        accent = accent
                    ) { enabled ->
                        showFps = enabled
                        context.getSharedPreferences("n64_hud_prefs", Context.MODE_PRIVATE)
                            .edit()
                            .putBoolean("show_fps", enabled)
                            .apply()
                    }
                    }
                }
                item {
                    SettingsSection("Extras · Controller Pak", accent) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(N64InputSettings.PakMode.entries) { mode ->
                            FilterChip(
                                selected = input.pakMode == mode,
                                onClick = { saveInput(input.copy(pakMode = mode)) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    }
                }
            }
            else -> {
                item {
                    SettingsSection("Controles touch", accent) {
                    TouchControlsPreview(
                        accent = accent,
                        refreshKey = input,
                        refreshTrigger = previewRefresh,
                        factory = { ctx -> N64GamepadOverlayView(ctx, input, previewMode = true) },
                        onEditFullscreen = {
                            touchEditor.launch(
                                TouchEditorActivity.intent(context, ConsoleSystem.NINTENDO_64)
                            )
                        }
                    )
                    Text("Botões N64 completos com multitouch.", style = MaterialTheme.typography.bodySmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(N64InputSettings.CButtonMode.entries) { mode ->
                            FilterChip(
                                selected = input.cButtonMode == mode,
                                onClick = { saveInput(input.copy(cButtonMode = mode)) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    Text("Smart Analog", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                    Text(
                        "Inteligente mantém o analógico N64 normal, ativa setas quando o D-pad está oculto e também usa perfis de compatibilidade para jogos digitais conhecidos. Use Analógico → D-pad para forçar esse comportamento.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(N64InputSettings.SmartAnalogMode.entries) { mode ->
                            FilterChip(
                                selected = input.smartAnalogMode == mode,
                                onClick = { saveInput(input.copy(smartAnalogMode = mode)) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    }
                }
                item {
                    SettingsSection("Controles touch · Overlay", accent) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(N64InputSettings.OverlayPreset.entries) { preset ->
                            FilterChip(
                                selected = input.overlayPreset == preset,
                                onClick = { saveInput(input.copy(overlayPreset = preset)) },
                                label = { Text(preset.label) }
                            )
                        }
                    }
                    PercentSlider(
                        title = "Opacidade geral",
                        value = (input.touchOpacity * 100).toInt().coerceIn(25, 100),
                        min = 25,
                        max = 100,
                        step = 5,
                        accent = accent
                    ) { value ->
                        saveInput(input.copy(touchOpacity = (value / 100f).coerceIn(0.25f, 1f)))
                    }
                    PercentSlider(
                        title = "Tamanho geral",
                        value = (input.touchScale * 100).toInt().coerceIn(72, 128),
                        min = 72,
                        max = 128,
                        step = 4,
                        accent = accent
                    ) { value ->
                        saveInput(input.copy(touchScale = (value / 100f).coerceIn(0.72f, 1.28f)))
                    }
                    ToggleRow(
                        title = "Fade automático",
                        subtitle = "Diminui a presença dos controles quando você não está tocando.",
                        checked = input.dynamicOpacity,
                        accent = accent
                    ) { saveInput(input.copy(dynamicOpacity = it)) }
                    ToggleRow(
                        title = "Mostrar D-pad",
                        subtitle = "Pode ser ocultado; o Smart Analog continua cobrindo jogos digitais conhecidos automaticamente.",
                        checked = input.showDpad,
                        accent = accent
                    ) { saveInput(input.copy(showDpad = it)) }
                    ToggleRow(
                        title = "Resposta tátil",
                        subtitle = "Vibração curta ao tocar nos controles virtuais.",
                        checked = input.haptics,
                        accent = accent
                    ) { saveInput(input.copy(haptics = it)) }
                    }
                }
                item {
                    SettingsSection("Analógico", accent) {
                    ToggleRow(
                        title = "Precisão radial",
                        subtitle = "Aplica deadzone uma única vez no host, preserva direção e amplia controle fino perto do centro sem reduzir alcance máximo.",
                        checked = input.precisionAnalog,
                        accent = accent
                    ) { saveInput(input.copy(precisionAnalog = it)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AssistChip(
                            onClick = { saveInput(input.copy(analogDeadzone = (input.analogDeadzone - 0.02f).coerceAtLeast(0.04f))) },
                            label = { Text("Deadzone −") }
                        )
                        Text("${(input.analogDeadzone * 100).toInt()}%")
                        AssistChip(
                            onClick = { saveInput(input.copy(analogDeadzone = (input.analogDeadzone + 0.02f).coerceAtMost(0.30f))) },
                            label = { Text("Deadzone +") }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AssistChip(
                            onClick = { saveInput(input.copy(analogSensitivity = (input.analogSensitivity - 0.05f).coerceAtLeast(0.70f))) },
                            label = { Text("Sens. −") }
                        )
                        Text("${(input.analogSensitivity * 100).toInt()}%")
                        AssistChip(
                            onClick = { saveInput(input.copy(analogSensitivity = (input.analogSensitivity + 0.05f).coerceAtMost(1.30f))) },
                            label = { Text("Sens. +") }
                        )
                    }
                    }
                }
            }
        }
    }
}
