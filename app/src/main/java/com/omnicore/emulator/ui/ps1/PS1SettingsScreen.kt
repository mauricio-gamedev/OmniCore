package com.omnicore.emulator.ui.ps1

import android.content.Intent
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.omnicore.emulator.model.ConsoleSystem
import com.omnicore.emulator.emulation.GamepadOverlayView
import com.omnicore.emulator.settings.InputSettings
import com.omnicore.emulator.settings.Ps1Settings
import com.omnicore.emulator.storage.Ps1Files
import com.omnicore.emulator.ui.components.ChoiceRow
import com.omnicore.emulator.ui.components.SectionNote
import com.omnicore.emulator.ui.components.SettingsPage
import com.omnicore.emulator.ui.components.SettingsSection
import com.omnicore.emulator.ui.components.SystemSettingsTabs
import com.omnicore.emulator.ui.components.PercentSlider
import com.omnicore.emulator.ui.components.ToggleRow
import com.omnicore.emulator.ui.components.TouchControlsPreview
import com.omnicore.emulator.ui.touch.TouchEditorActivity
import com.omnicore.emulator.ui.theme.systemAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PlayStation 1 settings as a full page (Alpha 10), in the same
 * section order as the other cores. UI only: the PS1 core and its
 * saved keys ([Ps1Settings]) are untouched, so existing choices load
 * exactly as before. Advanced toggles reuse the existing custom
 * config storage.
 */
@Composable
fun PS1SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accent = systemAccent(ConsoleSystem.PLAYSTATION_1)
    var config by remember { mutableStateOf(Ps1Settings.resolve(context)) }
    var biosCount by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var touchOpacity by remember {
        mutableIntStateOf((InputSettings.resolve(context).touchOpacity * 100).toInt())
    }
    var touchScale by remember {
        mutableIntStateOf((InputSettings.resolve(context).touchScale * 100).toInt())
    }
    var showFps by remember {
        mutableStateOf(InputSettings.resolve(context).showPerformanceHud)
    }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var previewRefresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        biosCount = withContext(Dispatchers.IO) { Ps1Files.biosFiles(context).size }
    }

    val biosPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) { Ps1Files.importBios(context, uri) }
            result.onSuccess {
                biosCount = withContext(Dispatchers.IO) { Ps1Files.biosFiles(context).size }
                message = "BIOS PS1 importada: ${it.name}"
            }.onFailure {
                message = it.message ?: "Não consegui importar essa BIOS."
            }
        }
    }

    fun saveCustom(next: Ps1Settings.Config) {
        Ps1Settings.saveCustom(context, next)
        config = Ps1Settings.resolve(context)
    }

    val touchEditor = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        touchOpacity = (InputSettings.resolve(context).touchOpacity * 100).toInt()
        touchScale = (InputSettings.resolve(context).touchScale * 100).toInt()
        previewRefresh++
    }

    SettingsPage(
        title = "PlayStation 1",
        subtitle = "PCSX-ReARMed • CUE/BIN • CHD/PBP • BIOS opcional",
        accent = accent,
        badge = "PS1",
        onBack = onBack,
        tabs = SystemSettingsTabs,
        selectedTab = selectedTab,
        onTabSelected = { selectedTab = it },
    ) {
        when (selectedTab) {
            0 -> {
                item {
                    SettingsSection("Preset", accent) {
                        SectionNote(config.preset.subtitle)
                        ChoiceRow(
                            title = "Perfil de desempenho",
                            options = Ps1Settings.Preset.entries
                                .filter { it != Ps1Settings.Preset.CUSTOM }.map { it.label },
                            selected = Ps1Settings.Preset.entries
                                .filter { it != Ps1Settings.Preset.CUSTOM }.indexOf(config.preset),
                            accent = accent
                        ) { index ->
                            val preset = Ps1Settings.Preset.entries
                                .filter { it != Ps1Settings.Preset.CUSTOM }[index]
                            Ps1Settings.savePreset(context, preset)
                            config = Ps1Settings.resolve(context)
                        }
                        SectionNote("Mexer nos ajustes avançados abaixo muda o preset para Custom.")
                    }
                }
                item {
                    SettingsSection("Extras", accent) {
                        SectionNote(
                            "Esses ajustes pertencem somente ao PlayStation 1. " +
                                "Saves e savestates continuam nos mesmos lugares de sempre."
                        )
                    }
                }
            }
            1 -> {
                item {
                    SettingsSection("Gráficos", accent) {
                        ChoiceRow(
                            title = "Formato da imagem",
                            options = Ps1Settings.AspectMode.entries.map { it.label },
                            selected = config.aspectMode.ordinal,
                            accent = accent
                        ) { index ->
                            val mode = Ps1Settings.AspectMode.entries[index]
                            Ps1Settings.saveAspectMode(context, mode)
                            config = Ps1Settings.resolve(context)
                        }
                        ToggleRow(
                            "Resolução aprimorada (NEON)",
                            "Renderiza o 3D em resolução maior. Custa desempenho.",
                            config.enhancedResolution,
                            accent
                        ) { saveCustom(config.copy(enhancedResolution = it)) }
                        ToggleRow(
                            "Aprimoramento sem o fundo 2D",
                            "Aplica a resolução aprimorada só no 3D, mantendo menus nítidos.",
                            config.enhancedSpeedHack,
                            accent
                        ) { saveCustom(config.copy(enhancedSpeedHack = it)) }
                        ToggleRow(
                            "Ajuste de texturas aprimoradas",
                            "Corrige texturas quando a resolução aprimorada está ligada.",
                            config.textureAdjustment,
                            accent
                        ) { saveCustom(config.copy(textureAdjustment = it)) }
                        ToggleRow(
                            "Dithering",
                            "Gradientes de cor como no hardware original.",
                            config.dithering,
                            accent
                        ) { saveCustom(config.copy(dithering = it)) }
                    }
                }
            }
            2 -> {
                item {
                    SettingsSection("Sistema e áudio", accent) {
                        SectionNote("BIOS: $biosCount arquivo(s) importado(s). A BIOS é opcional; traga a sua, obtida legalmente.")
                        Button(
                            onClick = { biosPicker.launch(arrayOf("application/octet-stream", "*/*")) },
                            modifier = Modifier.fillMaxWidth()
                        ) { androidx.compose.material3.Text("Importar BIOS PS1") }
                        message?.let { SectionNote(it) }
                        ToggleRow(
                            "Logo de boot da BIOS",
                            "Mostra a abertura clássica do PlayStation ao iniciar.",
                            config.showBiosBootLogo,
                            accent
                        ) {
                            Ps1Settings.saveBiosBootLogo(context, it)
                            config = Ps1Settings.resolve(context)
                        }
                        ChoiceRow(
                            title = "Interpolação de áudio (SPU)",
                            options = listOf("Simples", "Gaussiana", "Cúbica", "Desligada"),
                            selected = listOf("simple", "gaussian", "cubic", "off")
                                .indexOf(config.interpolation).coerceAtLeast(0),
                            accent = accent
                        ) { index ->
                            saveCustom(
                                config.copy(
                                    interpolation = listOf("simple", "gaussian", "cubic", "off")[index]
                                )
                            )
                        }
                        ToggleRow(
                            "GPU em thread separada",
                            "Pode ganhar desempenho; desligue se notar artefatos.",
                            config.threadedGpu,
                            accent
                        ) { saveCustom(config.copy(threadedGpu = it)) }
                        ToggleRow(
                            "Áudio em thread separada",
                            "SPU fora da thread principal.",
                            config.threadedSpu,
                            accent
                        ) { saveCustom(config.copy(threadedSpu = it)) }
                        ToggleRow(
                            "Frameskip automático",
                            "Pula quadros só quando o aparelho não acompanha o ritmo.",
                            config.frameskipAuto,
                            accent
                        ) { saveCustom(config.copy(frameskipAuto = it)) }
                        ToggleRow(
                            "Mostrar FPS",
                            "Exibe apenas o FPS atual durante o jogo.",
                            showFps,
                            accent
                        ) { enabled ->
                            showFps = enabled
                            context.getSharedPreferences("input_settings", Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean("show_performance_hud", enabled)
                                .apply()
                        }
                    }
                }
            }
            else -> {
                item {
                    SettingsSection("Controles touch", accent) {
                        TouchControlsPreview(
                            accent = accent,
                            refreshKey = touchOpacity to touchScale,
                            refreshTrigger = previewRefresh,
                            factory = { ctx -> GamepadOverlayView(ctx, previewMode = true) },
                            onEditFullscreen = {
                                touchEditor.launch(
                                    TouchEditorActivity.intent(context, ConsoleSystem.PLAYSTATION_1)
                                )
                            }
                        )
                        PercentSlider("Opacidade geral", touchOpacity, 35, 100, 5, accent) {
                            touchOpacity = it
                            InputSettings.saveTouchOpacity(context, it / 100f)
                        }
                        PercentSlider("Tamanho geral", touchScale, 80, 120, 5, accent) {
                            touchScale = it
                            InputSettings.saveTouchScale(context, it / 100f)
                        }
                        ToggleRow(
                            "DualShock (analógicos)",
                            "Controle analógico com vibração quando o jogo suporta.",
                            config.dualShock,
                            accent
                        ) {
                            Ps1Settings.saveDualShock(context, it)
                            config = Ps1Settings.resolve(context)
                        }
                    }
                }
            }
        }
    }
}
