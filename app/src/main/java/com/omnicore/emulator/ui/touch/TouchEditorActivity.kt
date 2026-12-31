package com.omnicore.emulator.ui.touch

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.omnicore.emulator.emulation.GamepadOverlayView
import com.omnicore.emulator.emulation.N64GamepadOverlayView
import com.omnicore.emulator.emulation.PS2GamepadOverlayView
import com.omnicore.emulator.emulation.PSPGamepadOverlayView
import com.omnicore.emulator.model.ConsoleSystem
import com.omnicore.emulator.settings.InputSettings
import com.omnicore.emulator.settings.N64InputSettings
import com.omnicore.emulator.settings.PS2InputSettings
import com.omnicore.emulator.settings.PSPSettings
import com.omnicore.emulator.ui.components.PercentSlider
import com.omnicore.emulator.ui.theme.OmniCoreTheme
import com.omnicore.emulator.ui.theme.systemAccent
import java.io.File

/**
 * Alpha 12 fullscreen landscape touch-controls editor.
 *
 * Antonio's correction: editing inside the small 16:9 preview made
 * buttons render at roughly half their in-game size and positions
 * stretch differently. This page is a real landscape screen, same
 * size as the game, hosting each core's real overlay in edit mode.
 * It resolves/saves through the exact same settings objects and
 * persisted layouts the games use — no new storage keys.
 *
 * A separate Activity (not a hub destination) because MainActivity
 * does not declare configChanges: forcing landscape there would
 * recreate it and wipe the hub navigation state.
 */
class TouchEditorActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val systemExtra = intent?.getStringExtra(EXTRA_SYSTEM)
        try {
            val system = runCatching {
                ConsoleSystem.valueOf(systemExtra.orEmpty())
            }.getOrNull()
            if (system == null) {
                finish()
                return
            }
            setContent {
                OmniCoreTheme {
                    TouchEditorScreen(system = system, onClose = { finish() })
                }
            }
            hideSystemBars()
        } catch (t: Throwable) {
            recordAndShowError(this, systemExtra, t, finishOnDismiss = true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        try {
            val decor = window.peekDecorView()
            if (decor == null) {
                Log.w(TAG, "Skipping hideSystemBars: DecorView not created yet (sdk=${Build.VERSION.SDK_INT})")
                return
            }
            decor.post {
                try {
                    if (isDestroyed || isFinishing) return@post
                    if (!decor.isAttachedToWindow) {
                        Log.w(TAG, "Skipping hideSystemBars: DecorView not attached (sdk=${Build.VERSION.SDK_INT})")
                        return@post
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val controller = decor.windowInsetsController ?: window.insetsController
                        if (controller == null) {
                            Log.w(TAG, "hideSystemBars: WindowInsetsController unavailable (sdk=${Build.VERSION.SDK_INT})")
                        } else {
                            controller.hide(WindowInsets.Type.systemBars())
                            controller.systemBarsBehavior =
                                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        }
                    } else {
                        decor.systemUiVisibility =
                            View.SYSTEM_UI_FLAG_FULLSCREEN or
                                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to hide system bars (sdk=${Build.VERSION.SDK_INT})", t)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to schedule hideSystemBars (sdk=${Build.VERSION.SDK_INT})", t)
        }
    }

    companion object {
        private const val TAG = "OmniCore-TouchEditor"
        private const val EXTRA_SYSTEM = "system"
        private const val CRASH_FILE = "last_editor_crash.txt"

        fun intent(context: Context, system: ConsoleSystem): Intent =
            Intent(context, TouchEditorActivity::class.java)
                .putExtra(EXTRA_SYSTEM, system.name)

        fun recordAndShowError(
            context: Context,
            systemName: String?,
            throwable: Throwable,
            finishOnDismiss: Boolean = false
        ) {
            Log.e(TAG, "Failed to open editor", throwable)
            val summary = buildString {
                append("system=").append(systemName ?: "unknown").append('\n')
                append("sdk=").append(Build.VERSION.SDK_INT).append('\n')
                append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
                append("exception=").append(throwable.javaClass.name).append('\n')
                append("message=").append(throwable.message ?: "(sem mensagem)").append('\n')
                append("stack:\n")
                throwable.stackTrace.take(15).forEach { frame ->
                    append("  at ").append(frame.toString()).append('\n')
                }
                throwable.cause?.let { cause ->
                    append("cause=").append(cause.javaClass.name)
                        .append(": ").append(cause.message ?: "(sem mensagem)").append('\n')
                    cause.stackTrace.take(8).forEach { frame ->
                        append("  at ").append(frame.toString()).append('\n')
                    }
                }
            }
            runCatching {
                File(context.filesDir, CRASH_FILE).writeText(summary)
            }
            val activity = context as? Activity
            if (activity == null || activity.isFinishing || activity.isDestroyed) {
                runCatching {
                    Toast.makeText(
                        context,
                        "Não foi possível abrir o editor: ${throwable.javaClass.simpleName}",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return
            }
            val shortMessage = "Não foi possível abrir o editor de controles.\n\n" +
                "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty().ifBlank { "erro inesperado" }}"
            activity.runOnUiThread {
                runCatching {
                    AlertDialog.Builder(activity)
                        .setTitle("Erro ao abrir editor")
                        .setMessage(shortMessage)
                        .setNeutralButton("Copiar log") { _, _ ->
                            runCatching {
                                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText("OmniCore-TouchEditor", summary))
                                Toast.makeText(activity, "Log copiado.", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setPositiveButton("Fechar", null)
                        .setOnDismissListener {
                            if (finishOnDismiss && !activity.isFinishing) activity.finish()
                        }
                        .show()
                }.onFailure {
                    if (finishOnDismiss && !activity.isFinishing) activity.finish()
                }
            }
        }
    }
}

private fun systemTitle(system: ConsoleSystem): String = when (system) {
    ConsoleSystem.PLAYSTATION_1 -> "PlayStation 1"
    ConsoleSystem.NINTENDO_64 -> "Nintendo 64"
    ConsoleSystem.PLAYSTATION_2 -> "PlayStation 2"
    ConsoleSystem.PSP -> "PlayStation Portable"
    else -> "Controles"
}

@Composable
private fun TouchEditorScreen(system: ConsoleSystem, onClose: () -> Unit) {
    val context = LocalContext.current
    val accent = systemAccent(system)
    var selected by remember { mutableStateOf<String?>(null) }
    var showPanel by remember { mutableStateOf(true) }
    var overlay by remember { mutableStateOf<View?>(null) }

    // Global opacity/size per core, in percent, same ranges as the
    // settings pages.
    var opacity by remember {
        mutableIntStateOf(
            when (system) {
                ConsoleSystem.PLAYSTATION_1 ->
                    (InputSettings.resolve(context).touchOpacity * 100).toInt()
                ConsoleSystem.NINTENDO_64 ->
                    (N64InputSettings.resolve(context).touchOpacity * 100).toInt()
                ConsoleSystem.PLAYSTATION_2 ->
                    (PS2InputSettings.resolve(context).touchOpacity * 100).toInt()
                else -> PSPSettings.controlOpacity(context)
            }
        )
    }
    var size by remember {
        mutableIntStateOf(
            when (system) {
                ConsoleSystem.PLAYSTATION_1 ->
                    (InputSettings.resolve(context).touchScale * 100).toInt()
                ConsoleSystem.NINTENDO_64 ->
                    (N64InputSettings.resolve(context).touchScale * 100).toInt()
                ConsoleSystem.PLAYSTATION_2 ->
                    (PS2InputSettings.resolve(context).touchScale * 100).toInt()
                else -> PSPSettings.controlSize(context)
            }
        )
    }

    fun applyGlobals() {
        when (val view = overlay) {
            is PSPGamepadOverlayView -> view.applyControlSettings(
                opacity, size, PSPSettings.smartOpacity(context)
            )
            // N64/PS2 overlays are scope-guard protected and take an
            // immutable config: the AndroidView below is keyed by
            // opacity/size, so slider changes recreate them.
            is N64GamepadOverlayView, is PS2GamepadOverlayView -> Unit
            is GamepadOverlayView -> {
                // PS1 overlay re-reads global config on layout rebuild;
                // toggling edit mode forces that rebuild.
                if (view.isEditing()) {
                    view.setEditMode(false)
                    view.setEditMode(true)
                }
            }
        }
    }

    fun saveOpacity(value: Int) {
        opacity = value
        when (system) {
            ConsoleSystem.PLAYSTATION_1 ->
                InputSettings.saveTouchOpacity(context, value / 100f)
            ConsoleSystem.NINTENDO_64 -> N64InputSettings.save(
                context,
                N64InputSettings.resolve(context).copy(touchOpacity = value / 100f)
            )
            ConsoleSystem.PLAYSTATION_2 -> PS2InputSettings.save(
                context,
                PS2InputSettings.resolve(context).copy(touchOpacity = value / 100f)
            )
            else -> PSPSettings.saveControlOpacity(context, value)
        }
        applyGlobals()
    }

    fun saveSize(value: Int) {
        size = value
        when (system) {
            ConsoleSystem.PLAYSTATION_1 ->
                InputSettings.saveTouchScale(context, value / 100f)
            ConsoleSystem.NINTENDO_64 -> N64InputSettings.save(
                context,
                N64InputSettings.resolve(context).copy(touchScale = value / 100f)
            )
            ConsoleSystem.PLAYSTATION_2 -> PS2InputSettings.save(
                context,
                PS2InputSettings.resolve(context).copy(touchScale = value / 100f)
            )
            else -> PSPSettings.saveControlSize(context, value)
        }
        applyGlobals()
    }

    val (opacityRange, sizeRange) = when (system) {
        ConsoleSystem.PLAYSTATION_1 -> (35 to 100) to (80 to 120)
        ConsoleSystem.NINTENDO_64 -> (25 to 100) to (72 to 128)
        ConsoleSystem.PLAYSTATION_2 -> (22 to 100) to (70 to 130)
        else -> (20 to 100) to (70 to 140)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF141824), Color(0xFF000000))
                )
            )
    ) {
        androidx.compose.runtime.key(if (system == ConsoleSystem.NINTENDO_64 || system == ConsoleSystem.PLAYSTATION_2) opacity to size else Unit) {
        AndroidView(
            factory = { ctx ->
                try {
                    val view: View = when (system) {
                        ConsoleSystem.PLAYSTATION_1 ->
                            GamepadOverlayView(ctx, previewMode = true).apply {
                                onEditFinished = onClose
                                setEditMode(true)
                            }
                        ConsoleSystem.NINTENDO_64 ->
                            N64GamepadOverlayView(
                                ctx, N64InputSettings.resolve(ctx)
                            ).apply {
                                setEditMode(true)
                            }
                        ConsoleSystem.PLAYSTATION_2 ->
                            PS2GamepadOverlayView(
                                ctx, PS2InputSettings.resolve(ctx), { _, _ -> }, { _, _ -> }
                            ).apply {
                                setEditMode(true)
                            }
                        else -> PSPGamepadOverlayView(ctx, previewMode = true).apply {
                            onSelectionChanged = { selected = it }
                            applyControlSettings(
                                opacity, size, PSPSettings.smartOpacity(ctx)
                            )
                            setEditMode(true)
                        }
                    }
                    overlay = view
                    view
                } catch (t: Throwable) {
                    TouchEditorActivity.recordAndShowError(
                        ctx, system.name, t, finishOnDismiss = true
                    )
                    View(ctx)
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        }

        // Top chrome: conclude, title/selection, per-control actions.
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = {
                    (overlay as? PSPGamepadOverlayView)?.finishEditMode()
                    onClose()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent, contentColor = Color(0xFF101018)
                )
            ) { Text("Concluir", fontWeight = FontWeight.Bold) }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    systemTitle(system),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    selected?.let { "Selecionado: $it" }
                        ?: "Arraste os controles para posicionar",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (system != ConsoleSystem.PLAYSTATION_1) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            when (val view = overlay) {
                                is N64GamepadOverlayView -> { view.adjustSelectedScale(-0.08f); selected = view.selectedControlLabel() }
                                is PS2GamepadOverlayView -> view.adjustSelectedScale(-0.08f)
                                is PSPGamepadOverlayView -> view.adjustSelectedScale(-0.1f)
                                else -> Unit
                            }
                        },
                        label = { Text("TAM −") }
                    )
                    FilterChip(
                        selected = false,
                        onClick = {
                            when (val view = overlay) {
                                is N64GamepadOverlayView -> { view.adjustSelectedScale(0.08f); selected = view.selectedControlLabel() }
                                is PS2GamepadOverlayView -> view.adjustSelectedScale(0.08f)
                                is PSPGamepadOverlayView -> view.adjustSelectedScale(0.1f)
                                else -> Unit
                            }
                        },
                        label = { Text("TAM +") }
                    )
                }
                if (system == ConsoleSystem.PSP) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            (overlay as? PSPGamepadOverlayView)?.toggleSelectedVisible()
                        },
                        label = { Text("Ocultar/mostrar") }
                    )
                    FilterChip(
                        selected = false,
                        onClick = {
                            (overlay as? PSPGamepadOverlayView)?.cancelEditMode()
                            onClose()
                        },
                        label = { Text("Cancelar") }
                    )
                }
                if (system != ConsoleSystem.PLAYSTATION_1) FilterChip(
                    selected = false,
                    onClick = {
                        when (val view = overlay) {
                            is N64GamepadOverlayView -> view.resetEditedLayout()
                            is PS2GamepadOverlayView -> view.resetEditedLayout()
                            is PSPGamepadOverlayView -> view.resetLayout()
                            else -> Unit
                        }
                        selected = null
                    },
                    label = { Text("Restaurar") }
                )
                FilterChip(
                    selected = showPanel,
                    onClick = { showPanel = !showPanel },
                    label = { Text("Ajustes") }
                )
            }
        }

        if (showPanel) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(0.62f)
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xCC101018))
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                PercentSlider(
                    "Opacidade geral", opacity,
                    opacityRange.first, opacityRange.second, 2, accent
                ) { saveOpacity(it) }
                PercentSlider(
                    "Tamanho geral", size,
                    sizeRange.first, sizeRange.second, 2, accent
                ) { saveSize(it) }
            }
        }
    }
}
