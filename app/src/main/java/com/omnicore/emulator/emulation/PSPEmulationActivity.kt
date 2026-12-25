package com.omnicore.emulator.emulation

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.LinearLayout
import android.app.AlertDialog
import android.widget.TextView
import android.widget.Toast
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.net.Uri
import android.widget.EditText
import android.widget.ScrollView
import com.omnicore.emulator.core.psp.PSPCheats
import com.omnicore.emulator.core.psp.PSPContentDetector
import com.omnicore.emulator.core.psp.PSPNativeBridge
import com.omnicore.emulator.core.psp.PSPRomPreparer
import com.omnicore.emulator.core.psp.PSPSmartProfile
import com.omnicore.emulator.model.ConsoleSystem
import com.omnicore.emulator.model.GameEntry
import com.omnicore.emulator.storage.PSPStorage
import com.omnicore.emulator.settings.PSPSettings
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/** Isolated PSP Activity; PPSSPP, EGL and audio run only in process :psp. */
class PSPEmulationActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var controls: PSPGamepadOverlayView
    private lateinit var statusView: TextView
    private lateinit var perfView: TextView
    private lateinit var gfxConfig: PSPSettings.Config
    private var perfVisible = false

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "OmniCore-PSP").apply {
            priority = Thread.NORM_PRIORITY
            isDaemon = true
        }
    }

    private lateinit var currentGame: GameEntry
    private lateinit var smartProfile: PSPSmartProfile.Profile
    @Volatile private var destroyed = false
    @Volatile private var activityResumed = false
    @Volatile private var surfaceReady = false
    @Volatile private var startupInProgress = false
    @Volatile private var started = false
    // Native session generation; every session-scoped bridge call
    // carries it so this Activity can never stop/pause a newer session
    // (and a previous Activity can never kill this one).
    @Volatile private var sessionGeneration = 0L
    @Volatile private var startFailed = false
    @Volatile private var preparationFailed = false
    @Volatile private var manualPaused = false
    @Volatile private var controlsVisible = true
    @Volatile private var surfaceGeneration = 0
    private var statusVisible = true
    private var lastNativeMessage = ""
    private var storagePaths: PSPStorage.Paths? = null
    @Volatile private var discId: String? = null
    @Volatile private var cheatGameTitle: String = ""
    private var preparedRom: File? = null
    @Volatile private var preparationFinished = false
    @Volatile private var attachFailed = false

    private val statusPoll = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (started) {
                val message = PSPNativeBridge.lastMessage()
                if (message.isNotBlank() && message != lastNativeMessage) {
                    lastNativeMessage = message
                    // Attach failure must be visible and retryable, not
                    // a silent black screen (Alpha 8).
                    attachFailed = "superfície gráfica" in message &&
                        "tentar de novo" in message
                    statusView.text = message
                    statusView.setBackgroundColor(
                        if (isErrorMessage(message)) Color.argb(225, 104, 20, 30)
                        else Color.argb(165, 12, 16, 29)
                    )
                    if (isErrorMessage(message)) {
                        statusVisible = true
                        statusView.visibility = View.VISIBLE
                    }
                }
                if (perfVisible) {
                    val stats = PSPNativeBridge.perfStats()
                    if (stats.isNotBlank()) perfView.text = stats
                }
                if (!PSPNativeBridge.isRunning()) {
                    // Core ended on its own: surface it as a retryable
                    // failure instead of a silent black screen.
                    started = false
                    startFailed = true
                    statusView.text = PSPNativeBridge.lastMessage()
                        .ifBlank { "Runtime PSP encerrado." } +
                        "\nToque aqui para tentar de novo."
                    statusView.setBackgroundColor(Color.argb(225, 104, 20, 30))
                    statusView.visibility = View.VISIBLE
                    statusVisible = true
                }
            }
            handler.postDelayed(this, STATUS_POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enterImmersiveMode()

        currentGame = gameFromIntent() ?: run {
            Toast.makeText(this, "Imagem PlayStation Portable inválida.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val detectedProfile = PSPSmartProfile.select(this)
        gfxConfig = PSPSettings.resolveConfig(this)
        perfVisible = PSPSettings.perfMeter(this)
        smartProfile = when (gfxConfig.resolutionMode) {
            1 -> detectedProfile.copy(
                internalResolution = 1,
                label = "Resolução manual 1×",
                reason = "resolução interna escolhida manualmente"
            )
            2 -> detectedProfile.copy(
                internalResolution = 2,
                label = "Resolução manual 2×",
                reason = "resolução interna escolhida manualmente"
            )
            else -> detectedProfile
        }
        buildUi()
        handler.post(statusPoll)
        prepareGameAsync(currentGame)
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)

        surfaceView = SurfaceView(this).apply {
            holder.setFormat(PixelFormat.RGBA_8888)
            holder.addCallback(this@PSPEmulationActivity)
        }
        root.addView(
            surfaceView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        controls = PSPGamepadOverlayView(this)
        root.addView(
            controls,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        statusView = TextView(this).apply {
            text = "PSP • preparando ${currentGame.title}…"
            setTextColor(Color.WHITE)
            textSize = 11f
            gravity = Gravity.CENTER
            maxLines = 4
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setBackgroundColor(Color.argb(185, 12, 16, 29))
        }
        statusView.setOnClickListener {
            when {
                preparationFailed && !destroyed -> {
                    preparationFailed = false
                    prepareGameAsync(currentGame)
                }
                startFailed && !destroyed -> {
                    startFailed = false
                    attemptStart()
                }
                attachFailed && started && !destroyed -> {
                    attachFailed = false
                    if (surfaceReady && ::surfaceView.isInitialized) {
                        PSPNativeBridge.attachSurface(
                            surfaceView.holder.surface, sessionGeneration
                        )
                        setPausedNative(
                            manualPaused ||
                                (::controls.isInitialized && controls.isEditMode())
                        )
                    }
                }
            }
        }
        root.addView(
            statusView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = dp(8) }
        )

        perfView = TextView(this).apply {
            text = "medindo…"
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setBackgroundColor(Color.argb(140, 0, 0, 0))
            visibility = if (perfVisible) View.VISIBLE else View.GONE
        }
        root.addView(
            perfView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { topMargin = dp(8); leftMargin = dp(8) }
        )

        val menuButton = TextView(this).apply {
            text = "⋮"
            contentDescription = "Menu do PSP"
            setTextColor(Color.WHITE)
            textSize = 25f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(72, 14, 18, 32))
            setOnClickListener { showQuickMenu(this) }
        }
        root.addView(
            menuButton,
            FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(7)
                rightMargin = dp(7)
            }
        )
    }

    private fun prepareGameAsync(game: GameEntry) {
        statusView.text = "PSP • preparando ROM e assets…"
        worker.execute {
            val result = runCatching {
                val paths = PSPStorage.prepare(this)
                val rom = PSPRomPreparer.prepare(this, game, paths).getOrThrow()
                discId = PSPContentDetector.readDiscId(rom)
                    ?: manualDiscId(game.id)
                paths to rom
            }
            runOnUiThread {
                if (destroyed) return@runOnUiThread
                result.onSuccess { (paths, rom) ->
                    storagePaths = paths
                    preparedRom = rom
                    preparationFinished = true
                    statusView.text = "PSP • aguardando superfície gráfica…"
                    attemptStart()
                }.onFailure { error ->
                    preparationFailed = true
                    statusView.text = "PSP • falha na preparação\n${error.message ?: error.javaClass.simpleName}\nToque aqui para tentar de novo."
                    statusView.setBackgroundColor(Color.argb(225, 104, 20, 30))
                    statusVisible = true
                }
            }
        }
    }

    private fun setPausedNative(paused: Boolean) {
        PSPNativeBridge.setPaused(paused, sessionGeneration)
    }

    private fun attemptStart() {
        if (destroyed || !surfaceReady || !preparationFinished ||
            startupInProgress || started || startFailed
        ) return
        val paths = storagePaths ?: return
        val rom = preparedRom ?: return
        val surface = surfaceView.holder.surface
        if (!surface.isValid) return

        startupInProgress = true
        statusView.text = "PSP • ${gfxConfig.preset.label} • ${smartProfile.label} (${smartProfile.internalResolution}×) • iniciando…"
        statusView.setBackgroundColor(Color.argb(185, 12, 16, 29))
        worker.execute {
            var generation = 0L
            var failure = ""
            try {
                if (!PSPNativeBridge.hasCore()) {
                    failure = "PPSSPP v2.0.2 não está no pacote. Verifique a compilação do core."
                } else if (surface.isValid) {
                    generation = PSPNativeBridge.start(
                        surface = surface,
                        romPath = rom.absolutePath,
                        systemDir = paths.system.absolutePath,
                        saveDir = paths.saves.absolutePath,
                        internalResolution = smartProfile.internalResolution,
                        coreOptions = gfxConfig.coreOptions(smartProfile.internalResolution)
                    )
                    if (generation == 0L) failure = PSPNativeBridge.lastMessage()
                } else {
                    failure = "A superfície gráfica do PSP não está disponível."
                }
            } catch (error: Throwable) {
                failure = error.message ?: error.javaClass.simpleName
            }

            if (generation != 0L && destroyed) {
                // Activity died during startup: this session is ours to
                // stop (onDestroy could not, the generation did not
                // exist yet when it queued its stop).
                PSPNativeBridge.stop(generation)
                generation = 0L
            }
            if (generation != 0L) {
                sessionGeneration = generation
                // Surface may have been destroyed while the core loaded
                // (file picker/minimize race): detach and keep the
                // session alive instead of stopping and reloading.
                if (!surfaceReady) PSPNativeBridge.detachSurface(generation)
                // Reapply the saved CWCheat list for this disc, like
                // PPSSPP does with Enable Cheats on.
                val id = discId
                val cheatPaths = storagePaths
                if (id != null && cheatPaths != null) {
                    val saved = PSPCheats.load(cheatPaths.cheats, id)
                    if (saved.isNotEmpty()) {
                        PSPNativeBridge.applyCheats(
                            saved.map { it.enabled to it.codeString() },
                            generation
                        )
                    }
                }
                PSPNativeBridge.setPaused(
                    !activityResumed || !surfaceReady || manualPaused, generation
                )
            }

            runOnUiThread {
                startupInProgress = false
                if (destroyed) return@runOnUiThread
                started = generation != 0L
                if (started) {
                    startFailed = false
                    lastNativeMessage = PSPNativeBridge.lastMessage()
                    statusView.text = lastNativeMessage.ifBlank { "PPSSPP iniciado." }
                    statusView.setBackgroundColor(Color.argb(165, 12, 16, 29))
                    // A fresh surface may already be waiting.
                    if (surfaceReady) {
                        PSPNativeBridge.attachSurface(
                            surfaceView.holder.surface, sessionGeneration
                        )
                        setPausedNative(
                            !activityResumed || manualPaused ||
                            (::controls.isInitialized && controls.isEditMode())
                        )
                    }
                } else {
                    startFailed = true
                    statusView.text = "PSP • falha ao iniciar\n" +
                        failure.ifBlank { "Confira a imagem e os assets PPSSPP." } +
                        "\nToque aqui para tentar de novo."
                    statusView.setBackgroundColor(Color.argb(225, 104, 20, 30))
                    statusVisible = true
                    statusView.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun showQuickMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            if (controls.isEditMode()) {
                menu.add(0, MENU_EDIT_DONE, 0, "Concluir edição (salvar layout)")
                menu.add(0, MENU_EDIT_CANCEL, 1, "Cancelar edição")
                menu.add(0, MENU_EDIT_BIGGER, 2, "Aumentar controle selecionado")
                menu.add(0, MENU_EDIT_SMALLER, 3, "Diminuir controle selecionado")
                menu.add(0, MENU_EDIT_OPACITY_UP, 4, "Mais opaco (selecionado)")
                menu.add(0, MENU_EDIT_OPACITY_DOWN, 5, "Mais transparente (selecionado)")
                menu.add(0, MENU_EDIT_TOGGLE_VISIBLE, 6, "Ocultar/mostrar selecionado")
                menu.add(0, MENU_EDIT_PRESETS, 7, "Presets de layout")
                menu.add(0, MENU_EDIT_RESET, 8, "Restaurar layout padrão")
            } else {
                menu.add(0, MENU_PAUSE, 0, if (manualPaused) "Continuar jogo" else "Pausar jogo")
                menu.add(0, MENU_SAVE_STATE, 1, "Salvar estado")
                menu.add(0, MENU_LOAD_STATE, 2, "Carregar estado")
                menu.add(0, MENU_GRAPHICS, 3, "Configurações do PSP (gráficos e desempenho)")
                menu.add(0, MENU_CONTROLS_SETTINGS, 4, "Configurar controles touch")
                menu.add(0, MENU_EDIT_START, 5, "Editar layout dos controles")
                menu.add(0, MENU_CONTROLS, 6, if (controlsVisible) "Ocultar controles touch" else "Mostrar controles touch")
                menu.add(0, MENU_STATUS, 7, if (statusVisible) "Ocultar status" else "Mostrar status")
                menu.add(0, MENU_PROFILE, 8, "Perfil inteligente")
                menu.add(
                    0, MENU_PERF, 9,
                    if (perfVisible) "Ocultar medidor de desempenho"
                    else "Mostrar medidor de desempenho"
                )
                menu.add(0, MENU_CHEATS, 10, "Cheats (CWCheat)")
                menu.add(0, MENU_EXIT, 11, "Sair do jogo")
            }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_PAUSE -> {
                        manualPaused = !manualPaused
                        controls.releaseAll()
                        PSPNativeBridge.releasePhysicalInput()
                        setPausedNative(manualPaused || !activityResumed)
                        Toast.makeText(
                            this@PSPEmulationActivity,
                            if (manualPaused) "PSP pausado" else "PSP continuando",
                            Toast.LENGTH_SHORT
                        ).show()
                        true
                    }
                    MENU_SAVE_STATE -> { showStateSlots(save = true); true }
                    MENU_LOAD_STATE -> { showStateSlots(save = false); true }
                    MENU_GRAPHICS -> { showGraphicsSettings(); true }
                    MENU_CONTROLS_SETTINGS -> { showControlsSettings(); true }
                    MENU_EDIT_START -> {
                        controlsVisible = true
                        controls.visibility = View.VISIBLE
                        controls.setEditMode(true)
                        if (started) setPausedNative(true)
                        Toast.makeText(
                            this@PSPEmulationActivity,
                            "Arraste os controles. Use o menu ⋮ para ajustar e concluir.",
                            Toast.LENGTH_LONG
                        ).show()
                        true
                    }
                    MENU_EDIT_DONE -> {
                        controls.finishEditMode()
                        if (started) setPausedNative(manualPaused || !activityResumed)
                        Toast.makeText(this@PSPEmulationActivity, "Layout dos controles salvo.", Toast.LENGTH_SHORT).show()
                        true
                    }
                    MENU_EDIT_CANCEL -> {
                        controls.cancelEditMode()
                        if (started) setPausedNative(manualPaused || !activityResumed)
                        Toast.makeText(this@PSPEmulationActivity, "Edição cancelada; layout anterior restaurado.", Toast.LENGTH_SHORT).show()
                        true
                    }
                    MENU_EDIT_BIGGER -> { editSelected { controls.adjustSelectedScale(+0.1f) }; true }
                    MENU_EDIT_SMALLER -> { editSelected { controls.adjustSelectedScale(-0.1f) }; true }
                    MENU_EDIT_OPACITY_UP -> { editSelected { controls.adjustSelectedOpacity(+10) }; true }
                    MENU_EDIT_OPACITY_DOWN -> { editSelected { controls.adjustSelectedOpacity(-10) }; true }
                    MENU_EDIT_TOGGLE_VISIBLE -> { editSelected { controls.toggleSelectedVisible() }; true }
                    MENU_EDIT_PRESETS -> { showPresetDialog(); true }
                    MENU_EDIT_RESET -> {
                        controls.resetLayout()
                        Toast.makeText(this@PSPEmulationActivity, "Layout padrão restaurado.", Toast.LENGTH_SHORT).show()
                        true
                    }
                    MENU_CONTROLS -> {
                        controlsVisible = !controlsVisible
                        if (!controlsVisible) controls.releaseAll()
                        controls.visibility = if (controlsVisible) View.VISIBLE else View.GONE
                        true
                    }
                    MENU_STATUS -> {
                        statusVisible = !statusVisible
                        statusView.visibility = if (statusVisible) View.VISIBLE else View.GONE
                        true
                    }
                    MENU_PERF -> {
                        perfVisible = !perfVisible
                        PSPSettings.savePerfMeter(this@PSPEmulationActivity, perfVisible)
                        perfView.visibility = if (perfVisible) View.VISIBLE else View.GONE
                        if (perfVisible) perfView.text = "medindo…"
                        true
                    }
                    MENU_PROFILE -> {
                        Toast.makeText(
                            this@PSPEmulationActivity,
                            smartProfile.summary,
                            Toast.LENGTH_LONG
                        ).show()
                        true
                    }
                    MENU_CHEATS -> { showCheatsDialog(); true }
                    MENU_EXIT -> { finish(); true }
                    else -> false
                }
            }
            show()
        }
    }

    private fun editSelected(action: () -> Boolean) {
        if (!action()) {
            Toast.makeText(this, "Toque em um controle para selecionar primeiro.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPresetDialog() {
        val presets = arrayOf("Padrão (confortável)", "Compacto (libera o centro)", "Grande (botões maiores)")
        val keys = arrayOf("padrao", "compacto", "grande")
        val current = keys.indexOf(PSPSettings.controlPreset(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Preset de layout")
            .setSingleChoiceItems(presets, current) { dialog, which ->
                controls.applyPreset(keys[which])
                Toast.makeText(this, "Preset aplicado: ${presets[which]}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    // ---- savestate slots ------------------------------------------------------

    private fun showStateSlots(save: Boolean) {
        val paths = storagePaths
        if (!started || paths == null) {
            Toast.makeText(this, "O jogo ainda não está rodando.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = (1..PSPStorage.MAX_STATE_SLOTS).map { slot ->
            val file = PSPStorage.stateFile(paths, currentGame.id, slot)
            if (file.isFile && file.length() > 0L) {
                val whenText = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
                    .format(Date(file.lastModified()))
                val sizeMb = file.length() / (1024.0 * 1024.0)
                "Slot $slot — $whenText • ${String.format(Locale.US, "%.1f", sizeMb)} MB"
            } else {
                "Slot $slot — vazio"
            }
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(if (save) "Salvar estado" else "Carregar estado")
            .setItems(labels) { _, which ->
                val slot = which + 1
                val file = PSPStorage.stateFile(paths, currentGame.id, slot)
                if (save && file.isFile && file.length() > 0L) {
                    AlertDialog.Builder(this)
                        .setTitle("Sobrescrever o slot $slot?")
                        .setMessage("O estado atual desse slot será substituído.")
                        .setPositiveButton("Sobrescrever") { _, _ -> runStateOperation(save = true, slot, file) }
                        .setNegativeButton("Cancelar", null)
                        .show()
                } else if (!save && (!file.isFile || file.length() <= 0L)) {
                    Toast.makeText(this, "Slot $slot vazio.", Toast.LENGTH_SHORT).show()
                } else {
                    runStateOperation(save, slot, file)
                }
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun runStateOperation(save: Boolean, slot: Int, file: File) {
        controls.releaseAll()
        PSPNativeBridge.releasePhysicalInput()
        if (started) setPausedNative(true)
        Toast.makeText(
            this,
            if (save) "Salvando estado no slot $slot…" else "Carregando estado do slot $slot…",
            Toast.LENGTH_SHORT
        ).show()
        worker.execute {
            val success = if (save) {
                PSPNativeBridge.saveState(file.absolutePath, sessionGeneration)
            } else {
                PSPNativeBridge.loadState(file.absolutePath, sessionGeneration)
            }
            val message = PSPNativeBridge.lastMessage()
            runOnUiThread {
                if (started && !destroyed) {
                    setPausedNative(manualPaused || !activityResumed || controls.isEditMode())
                }
                if (destroyed) return@runOnUiThread
                Toast.makeText(
                    this,
                    if (success) {
                        if (save) "Estado salvo no slot $slot." else "Estado do slot $slot carregado."
                    } else {
                        message.ifBlank {
                            if (save) "Falha ao salvar o estado." else "Falha ao carregar o estado."
                        }
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ---- CWCheat ---------------------------------------------------------

    private fun manualDiscId(gameId: String): String? =
        getSharedPreferences("psp_cheats", Context.MODE_PRIVATE)
            .getString("disc_id_$gameId", null)
            ?.let { PSPCheats.normalizeDiscId(it) }

    private fun pauseForDialog() {
        controls.releaseAll()
        PSPNativeBridge.releasePhysicalInput()
        if (started) setPausedNative(true)
    }

    private fun restoreAfterDialog() {
        if (started && !destroyed) {
            setPausedNative(manualPaused || !activityResumed || controls.isEditMode())
        }
    }

    private fun showCheatsDialog() {
        val paths = storagePaths
        if (paths == null) {
            Toast.makeText(this, "O jogo ainda está preparando.", Toast.LENGTH_SHORT).show()
            return
        }
        val id = discId
        if (id == null) {
            // Without a proven disc id we cannot match a cheat.db section
            // safely; let the user type the id consciously instead of
            // guessing a region.
            pauseForDialog()
            val input = EditText(this).apply {
                hint = "Ex.: ULUS-12345"
                setSingleLine(true)
            }
            AlertDialog.Builder(this)
                .setTitle("ID do jogo não detectado")
                .setMessage(
                    "Não consegui ler o ID deste jogo no conteúdo. " +
                        "Informe o ID exato (com a região certa) para usar cheats."
                )
                .setView(input)
                .setPositiveButton("Salvar ID") { _, _ ->
                    val normalized = PSPCheats.normalizeDiscId(input.text.toString())
                    if (normalized == null) {
                        Toast.makeText(this, "ID inválido. Use o formato ULUS-12345.", Toast.LENGTH_LONG).show()
                        restoreAfterDialog()
                    } else {
                        discId = normalized
                        getSharedPreferences("psp_cheats", Context.MODE_PRIVATE).edit()
                            .putString("disc_id_${currentGame.id}", normalized).apply()
                        showCheatsDialog()
                    }
                }
                .setNegativeButton("Cancelar") { _, _ -> restoreAfterDialog() }
                .setOnCancelListener { restoreAfterDialog() }
                .show()
            return
        }

        pauseForDialog()
        var cheatDialog: AlertDialog? = null
        val cheats = PSPCheats.load(paths.cheats, id).toMutableList()
        val density = resources.displayMetrics.density
        val padding = (16 * density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        layout.addView(TextView(this).apply {
            text = buildString {
                append("Jogo: ").append(id)
                if (cheatGameTitle.isNotBlank()) append(" • ").append(cheatGameTitle)
                append("\n")
                append(
                    if (cheats.isEmpty()) {
                        "Nenhum cheat ainda. Importe seu cheat.db ou adicione um manual."
                    } else {
                        "${cheats.count { it.enabled }} de ${cheats.size} cheats ligados. " +
                            "Tocar liga/desliga na hora; segurar remove."
                    }
                )
            }
            textSize = 13f
        })
        cheats.forEachIndexed { index, cheat ->
            val box = CheckBox(this).apply {
                text = cheat.name
                isChecked = cheat.enabled
                setOnCheckedChangeListener { _, checked ->
                    cheats[index] = cheats[index].copy(enabled = checked)
                    persistAndApplyCheats(paths, id, cheats)
                }
                setOnLongClickListener {
                    AlertDialog.Builder(this@PSPEmulationActivity)
                        .setTitle("Remover cheat?")
                        .setMessage(cheat.name)
                        .setPositiveButton("Remover") { _, _ ->
                            cheats.removeAt(index)
                            persistAndApplyCheats(paths, id, cheats)
                            // Close the list: row indices shifted, and a
                            // stale row must never toggle the wrong cheat.
                            cheatDialog?.dismiss()
                            restoreAfterDialog()
                            Toast.makeText(
                                this@PSPEmulationActivity,
                                "Cheat removido.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                    true
                }
            }
            layout.addView(box)
        }
        val scroll = ScrollView(this).apply { addView(layout) }
        cheatDialog = AlertDialog.Builder(this)
            .setTitle("Cheats (CWCheat)")
            .setView(scroll)
            .setPositiveButton("Importar cheat.db") { _, _ -> pickCheatDatabase() }
            .setNeutralButton("Adicionar manual") { _, _ -> showManualCheatDialog(paths, id, cheats) }
            .setNegativeButton("Fechar") { _, _ -> restoreAfterDialog() }
            .setOnCancelListener { restoreAfterDialog() }
            .show()
    }

    private fun persistAndApplyCheats(
        paths: PSPStorage.Paths,
        id: String,
        cheats: List<PSPCheats.Cheat>
    ) {
        val snapshot = cheats.toList()
        worker.execute {
            PSPCheats.save(paths.cheats, id, cheatGameTitle, snapshot)
            if (started) {
                val ok = PSPNativeBridge.applyCheats(
                    snapshot.map { it.enabled to it.codeString() },
                    sessionGeneration
                )
                if (!ok) {
                    val message = PSPNativeBridge.lastMessage()
                    runOnUiThread {
                        if (!destroyed) {
                            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private fun pickCheatDatabase() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        runCatching { startActivityForResult(intent, REQUEST_CHEAT_DB) }
            .onFailure {
                Toast.makeText(this, "Nenhum seletor de arquivos disponível.", Toast.LENGTH_LONG).show()
                restoreAfterDialog()
            }
    }

    @Deprecated("Activity result kept simple for the isolated PSP process")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CHEAT_DB) return
        val uri: Uri? = data?.data
        val paths = storagePaths
        val id = discId
        if (resultCode != RESULT_OK || uri == null || paths == null || id == null) {
            restoreAfterDialog()
            return
        }
        Toast.makeText(this, "Importando cheat.db…", Toast.LENGTH_SHORT).show()
        worker.execute {
            val outcome = runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val buffer = ByteArray(PSPCheats.MAX_DATABASE_BYTES + 1)
                    var total = 0
                    while (total < buffer.size) {
                        val read = input.read(buffer, total, buffer.size - total)
                        if (read < 0) break
                        total += read
                    }
                    require(total <= PSPCheats.MAX_DATABASE_BYTES) {
                        "cheat.db maior que ${PSPCheats.MAX_DATABASE_BYTES / (1024 * 1024)} MB."
                    }
                    buffer.copyOf(total)
                } ?: error("Não foi possível abrir o arquivo escolhido.")
                val result = PSPCheats.parseDatabase(PSPCheats.decodeDatabase(bytes), id)
                if (result.cheats.isEmpty()) {
                    "Nenhum cheat para $id nesse arquivo " +
                        "(${result.sectionsSeen} jogos no banco). Confira a região do jogo."
                } else {
                    if (result.gameTitle.isNotBlank()) cheatGameTitle = result.gameTitle
                    val existing = PSPCheats.load(paths.cheats, id)
                    val merged = PSPCheats.merge(existing, result.cheats)
                    PSPCheats.save(paths.cheats, id, cheatGameTitle, merged)
                    if (started) {
                        PSPNativeBridge.applyCheats(
                            merged.map { it.enabled to it.codeString() },
                            sessionGeneration
                        )
                    }
                    buildString {
                        append("${result.cheats.size} cheats importados para $id")
                        if (result.malformedLines > 0) {
                            append(" (${result.malformedLines} linhas inválidas ignoradas)")
                        }
                        if (result.truncated) append(" — lista truncada no limite de segurança")
                        append(". Abra Cheats no menu para ligar.")
                    }
                }
            }
            runOnUiThread {
                restoreAfterDialog()
                if (destroyed) return@runOnUiThread
                Toast.makeText(
                    this,
                    outcome.getOrElse { it.message ?: "Falha ao importar o cheat.db." },
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showManualCheatDialog(
        paths: PSPStorage.Paths,
        id: String,
        cheats: MutableList<PSPCheats.Cheat>
    ) {
        val density = resources.displayMetrics.density
        val padding = (16 * density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        val nameInput = EditText(this).apply {
            hint = "Nome do cheat"
            setSingleLine(true)
        }
        val codeInput = EditText(this).apply {
            hint = "_L 0x20001000 0x00000001"
            minLines = 3
        }
        layout.addView(nameInput)
        layout.addView(codeInput)
        AlertDialog.Builder(this)
            .setTitle("Cheat manual (CWCheat)")
            .setView(layout)
            .setPositiveButton("Adicionar") { _, _ ->
                val cheat = PSPCheats.manualCheat(
                    nameInput.text.toString(),
                    codeInput.text.toString()
                )
                if (cheat == null) {
                    Toast.makeText(
                        this,
                        "Código inválido. Use linhas _L 0xADDR 0xVALOR.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    cheats += cheat
                    persistAndApplyCheats(paths, id, cheats)
                    Toast.makeText(this, "Cheat adicionado e ligado.", Toast.LENGTH_SHORT).show()
                }
                restoreAfterDialog()
            }
            .setNegativeButton("Cancelar") { _, _ -> restoreAfterDialog() }
            .setOnCancelListener { restoreAfterDialog() }
            .show()
    }

    /**
     * PSP configuration in the same shape as the other cores: named
     * presets (Desempenho/Equilibrado/Qualidade) plus a manual
     * Personalizado mode. Every option maps to a real PPSSPP 2.0.2
     * libretro core option. Texture/anisotropic/effects options apply
     * live; resolution, ISO cache, fast memory, I/O timing and buffered
     * graphics commands apply on the next game start.
     */
    private fun showGraphicsSettings() {
        val density = resources.displayMetrics.density
        val padding = (16 * density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        val current = PSPSettings.resolveConfig(this)

        val presetGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val presetButtons = PSPSettings.GfxPreset.entries.map { preset ->
            RadioButton(this).apply {
                text = "${preset.label} — ${preset.subtitle}"
                textSize = 14f
                isChecked = preset == current.preset
            }.also { presetGroup.addView(it) }
        }
        layout.addView(TextView(this).apply {
            text = "Preset"
            textSize = 16f
        })
        layout.addView(presetGroup)
        layout.addView(TextView(this).apply {
            text = "Ajustes abaixo valem para o Personalizado; mexer em qualquer um muda o preset para Personalizado."
            textSize = 12f
        })

        fun markCustom() {
            presetButtons.forEach {
                it.isChecked = it == presetButtons[PSPSettings.GfxPreset.CUSTOM.ordinal]
            }
        }

        fun spinner(label: String, labels: List<String>, selected: Int): Spinner {
            layout.addView(TextView(this).apply {
                text = label
                textSize = 14f
            })
            val spinner = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@PSPEmulationActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    labels
                )
                setSelection(selected.coerceIn(0, labels.lastIndex))
                onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    private var first = true
                    override fun onItemSelected(
                        parent: android.widget.AdapterView<*>?, view: View?,
                        position: Int, id: Long
                    ) {
                        if (first) first = false else markCustom()
                    }
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                }
            }
            layout.addView(spinner)
            return spinner
        }

        fun check(label: String, checked: Boolean, marksCustom: Boolean = true): CheckBox {
            val box = CheckBox(this).apply {
                text = label
                textSize = 14f
                isChecked = checked
                setOnCheckedChangeListener { _, _ -> if (marksCustom) markCustom() }
            }
            layout.addView(box)
            return box
        }

        val resolution = spinner(
            "Resolução interna (vale ao reiniciar o jogo)",
            listOf("Automática (perfil inteligente)", "1× (480×272)", "2× (960×544)"),
            current.resolutionMode
        )
        val textureFiltering = spinner(
            "Filtragem de textura",
            PSPSettings.TextureFiltering.entries.map { it.label },
            current.textureFiltering.ordinal
        )
        val anisotropicValues = listOf(0, 2, 4, 8, 16)
        val anisotropic = spinner(
            "Filtro anisotrópico (texturas em ângulo)",
            listOf("Desligado", "2×", "4×", "8×", "16×"),
            anisotropicValues.indexOf(current.anisotropic).coerceAtLeast(0)
        )
        val lowerEffects = spinner(
            "Efeitos em resolução menor (mais leve, pode mudar o visual)",
            PSPSettings.LowerEffects.entries.map { it.label },
            current.lowerEffects.ordinal
        )
        val ioTiming = spinner(
            "Temporização de leitura (vale ao reiniciar o jogo)",
            PSPSettings.IoTiming.entries.map { it.label },
            current.ioTiming.ordinal
        )
        val inflight = spinner(
            "Buffer de comandos gráficos (vale ao reiniciar o jogo)",
            listOf("Sem buffer (menos atraso)", "Até 1 quadro", "Até 2 quadros"),
            current.inflightFrames
        )
        val smart2d = check("Filtragem 2D inteligente", current.smart2dFiltering)
        val skipBuffer = check(
            "Pular efeitos de buffer (mais rápido; alguns jogos podem não desenhar)",
            current.skipBufferEffects
        )
        val skipReadbacks = check(
            "Pular leituras da GPU (mais rápido; alguns jogos precisam delas)",
            current.skipGpuReadbacks
        )
        val fastMemory = check(
            "Memória rápida (vale ao reiniciar; desligue se o jogo travar)",
            current.fastMemory
        )
        val cacheIso = check(
            "Cache do ISO inteiro na RAM (vale ao reiniciar; usa muita memória)",
            current.cacheIsoInRam
        )
        val frameDuplication = check(
            "Duplicar quadros até 60 Hz (suaviza jogos de 30 FPS)",
            current.frameDuplication
        )
        val lowLatency = check(
            "Temporização de baixa latência (menos atraso, um pouco mais de CPU)",
            current.lowLatencyTiming
        )
        val meter = check("Medidor de desempenho na tela", perfVisible, marksCustom = false)

        val scroll = android.widget.ScrollView(this).apply { addView(layout) }
        AlertDialog.Builder(this)
            .setTitle("Configurações do PSP")
            .setView(scroll)
            .setPositiveButton("Salvar") { _, _ ->
                val chosenPreset = PSPSettings.GfxPreset.entries[
                    presetButtons.indexOfFirst { it.isChecked }
                        .coerceAtLeast(PSPSettings.GfxPreset.BALANCED.ordinal)
                ]
                val saved = if (chosenPreset == PSPSettings.GfxPreset.CUSTOM) {
                    PSPSettings.Config(
                        preset = PSPSettings.GfxPreset.CUSTOM,
                        resolutionMode = resolution.selectedItemPosition,
                        textureFiltering =
                            PSPSettings.TextureFiltering.entries[textureFiltering.selectedItemPosition],
                        anisotropic = anisotropicValues[anisotropic.selectedItemPosition],
                        smart2dFiltering = smart2d.isChecked,
                        lowerEffects =
                            PSPSettings.LowerEffects.entries[lowerEffects.selectedItemPosition],
                        skipBufferEffects = skipBuffer.isChecked,
                        skipGpuReadbacks = skipReadbacks.isChecked,
                        fastMemory = fastMemory.isChecked,
                        ioTiming = PSPSettings.IoTiming.entries[ioTiming.selectedItemPosition],
                        cacheIsoInRam = cacheIso.isChecked,
                        inflightFrames = inflight.selectedItemPosition,
                        frameDuplication = frameDuplication.isChecked,
                        lowLatencyTiming = lowLatency.isChecked
                    ).also { PSPSettings.saveCustomConfig(this, it) }
                } else {
                    PSPSettings.saveGfxPreset(this, chosenPreset)
                    PSPSettings.resolveConfig(this)
                }
                val restartNeeded = saved.resolutionMode != gfxConfig.resolutionMode ||
                    saved.cacheIsoInRam != gfxConfig.cacheIsoInRam ||
                    saved.fastMemory != gfxConfig.fastMemory ||
                    saved.ioTiming != gfxConfig.ioTiming ||
                    saved.inflightFrames != gfxConfig.inflightFrames
                gfxConfig = saved
                perfVisible = meter.isChecked
                PSPSettings.savePerfMeter(this, perfVisible)
                perfView.visibility = if (perfVisible) View.VISIBLE else View.GONE
                if (started) {
                    // Live options reach the core on the next frame; the
                    // host ignores restart-only keys in this update.
                    PSPNativeBridge.updateCoreOptions(
                        saved.coreOptions(smartProfile.internalResolution),
                        sessionGeneration
                    )
                }
                Toast.makeText(
                    this,
                    if (restartNeeded) {
                        "Configurações salvas. Resolução/cache/memória/buffer valem ao reiniciar o jogo; o resto já foi aplicado."
                    } else {
                        "Configurações do PSP aplicadas (${saved.preset.label})."
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showControlsSettings() {
        val density = resources.displayMetrics.density
        val padding = (16 * density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }
        fun slider(label: String, max: Int, progress: Int, format: (Int) -> String): Pair<TextView, SeekBar> {
            val text = TextView(this).apply { textSize = 14f }
            val bar = SeekBar(this).apply {
                this.max = max
                this.progress = progress
            }
            fun update() { text.text = "$label: ${format(bar.progress)}" }
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) = update()
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
            update()
            layout.addView(text)
            layout.addView(bar)
            return text to bar
        }
        val (_, opacity) = slider("Opacidade geral", 80, PSPSettings.controlOpacity(this) - 20) { "${it + 20}%" }
        val (_, size) = slider("Tamanho geral", 70, PSPSettings.controlSize(this) - 70) { "${it + 70}%" }
        val (_, deadzone) = slider("Zona morta do analógico", 40, PSPSettings.analogDeadzone(this)) { "$it%" }
        val (_, sensitivity) = slider(
            "Sensibilidade do analógico", 150, PSPSettings.analogSensitivity(this) - 50
        ) { "${it + 50}%" }
        val (_, vibration) = slider("Vibração ao tocar", 100, PSPSettings.vibrationIntensity(this)) {
            if (it == 0) "desligada" else "$it%"
        }
        val smart = CheckBox(this).apply {
            text = "Opacidade inteligente (mais discretos quando não usados)"
            isChecked = PSPSettings.smartOpacity(this@PSPEmulationActivity)
        }
        layout.addView(smart)
        val floating = CheckBox(this).apply {
            text = "Analógico flutuante (nasce onde o polegar toca e segue o dedo)"
            isChecked = PSPSettings.analogFloating(this@PSPEmulationActivity)
        }
        layout.addView(floating)
        val hint = TextView(this).apply {
            text = "Para mover, redimensionar ou ocultar cada botão: menu ⋮ → Editar layout dos controles."
            textSize = 12f
        }
        layout.addView(hint)
        val scroll = android.widget.ScrollView(this).apply { addView(layout) }
        AlertDialog.Builder(this)
            .setTitle("Controles touch do PSP")
            .setView(scroll)
            .setPositiveButton("Salvar") { _, _ ->
                val opacityValue = opacity.progress + 20
                val sizeValue = size.progress + 70
                PSPSettings.saveControlOpacity(this, opacityValue)
                PSPSettings.saveControlSize(this, sizeValue)
                PSPSettings.saveSmartOpacity(this, smart.isChecked)
                PSPSettings.saveAnalogDeadzone(this, deadzone.progress)
                PSPSettings.saveAnalogSensitivity(this, sensitivity.progress + 50)
                PSPSettings.saveVibrationIntensity(this, vibration.progress)
                PSPSettings.saveAnalogFloating(this, floating.isChecked)
                controls.applyControlSettings(opacityValue, sizeValue, smart.isChecked)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isGamepadSource(event.source)) {
            val button = when (event.keyCode) {
                KeyEvent.KEYCODE_BUTTON_A -> 0
                KeyEvent.KEYCODE_BUTTON_B -> 8
                KeyEvent.KEYCODE_BUTTON_X -> 1
                KeyEvent.KEYCODE_BUTTON_Y -> 9
                KeyEvent.KEYCODE_BUTTON_L1 -> 10
                KeyEvent.KEYCODE_BUTTON_R1 -> 11
                KeyEvent.KEYCODE_BUTTON_SELECT,
                KeyEvent.KEYCODE_BUTTON_Z -> 2
                KeyEvent.KEYCODE_BUTTON_START -> 3
                KeyEvent.KEYCODE_DPAD_UP -> 4
                KeyEvent.KEYCODE_DPAD_DOWN -> 5
                KeyEvent.KEYCODE_DPAD_LEFT -> 6
                KeyEvent.KEYCODE_DPAD_RIGHT -> 7
                else -> -1
            }
            if (button >= 0) {
                PSPNativeBridge.setPhysicalButton(
                    button, event.deviceId, event.keyCode, event.action == KeyEvent.ACTION_DOWN
                )
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_MOVE && isGamepadSource(event.source)) {
            val x = shapeAxis(event.getAxisValue(MotionEvent.AXIS_X))
            val y = shapeAxis(event.getAxisValue(MotionEvent.AXIS_Y))
            PSPNativeBridge.setPhysicalAnalog(event.deviceId, x, y)
            PSPNativeBridge.setPhysicalHat(
                event.deviceId,
                event.getAxisValue(MotionEvent.AXIS_HAT_X),
                event.getAxisValue(MotionEvent.AXIS_HAT_Y)
            )
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private fun shapeAxis(value: Float): Float {
        val clamped = value.coerceIn(-1f, 1f)
        val absolute = abs(clamped)
        return if (absolute <= ANALOG_DEADZONE) 0f else
            (if (clamped < 0f) -1f else 1f) *
                ((absolute - ANALOG_DEADZONE) / (1f - ANALOG_DEADZONE)).coerceIn(0f, 1f)
    }

    private fun isGamepadSource(source: Int): Boolean =
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
            source and InputDevice.SOURCE_DPAD == InputDevice.SOURCE_DPAD

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceGeneration++
        surfaceReady = holder.surface.isValid
        if (started && sessionGeneration != 0L) {
            // Returning from the cheat.db picker / minimize: reattach
            // the new surface to the SAME session. No reload, no
            // shader recompile, game continues where it stopped.
            PSPNativeBridge.attachSurface(holder.surface, sessionGeneration)
            setPausedNative(
                !activityResumed || manualPaused ||
                            (::controls.isInitialized && controls.isEditMode())
            )
        } else {
            startFailed = false
            attemptStart()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = holder.surface.isValid
        if (started && sessionGeneration != 0L) {
            PSPNativeBridge.attachSurface(holder.surface, sessionGeneration)
        } else {
            attemptStart()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceGeneration++
        surfaceReady = false
        // Opening the cheat.db file picker (or minimizing) destroys the
        // surface but must NOT stop the core: detach and pause, keep
        // the session alive. Only a real exit (onDestroy) stops it.
        if (started && !destroyed && !isFinishing) {
            PSPNativeBridge.detachSurface(sessionGeneration)
            setPausedNative(true)
        }
        PSPNativeBridge.releasePhysicalInput()
    }

    override fun onPause() {
        activityResumed = false
        if (::controls.isInitialized) controls.releaseAll()
        PSPNativeBridge.releasePhysicalInput()
        if (started) setPausedNative(true)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        enterImmersiveMode()
        if (started && sessionGeneration != 0L) {
            if (surfaceReady && ::surfaceView.isInitialized) {
                PSPNativeBridge.attachSurface(
                    surfaceView.holder.surface, sessionGeneration
                )
            }
            setPausedNative(
                manualPaused || !surfaceReady ||
                    (::controls.isInitialized && controls.isEditMode())
            )
        } else if (::surfaceView.isInitialized) {
            startFailed = false
            attemptStart()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        if (::controls.isInitialized) controls.releaseAll()
        runCatching {
            worker.execute {
                PSPNativeBridge.releasePhysicalInput()
                // Read the generation inside the task: startup may have
                // completed after onDestroy queued this. The native
                // side ignores the stop if a newer session already
                // replaced ours, and a newer start waits for this stop
                // on the lifecycle lock instead of racing it.
                PSPNativeBridge.stop(sessionGeneration)
                if (isFinishing) {
                    // Alpha 8: a real exit ends the :psp process after
                    // the ordered stop, so the next game always starts
                    // in a clean process. Reinitialising PPSSPP in a
                    // process that already ran it left exit/re-enter
                    // on a black screen until the app was killed;
                    // this is that same clean slate, automatic.
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(0)
                }
            }
        }
        worker.shutdown()
        super.onDestroy()
    }

    private fun enterImmersiveMode() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    private fun gameFromIntent(): GameEntry? {
        val id = intent.getStringExtra(EXTRA_GAME_ID).orEmpty()
        val title = intent.getStringExtra(EXTRA_GAME_TITLE).orEmpty()
        val uri = intent.getStringExtra(EXTRA_GAME_URI).orEmpty()
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME).orEmpty()
        if (id.isBlank() || uri.isBlank() || fileName.isBlank()) return null
        val size = intent.getLongExtra(EXTRA_SIZE_BYTES, 0L)
        if (size < 0L) return null
        return GameEntry(
            id = id,
            title = title.ifBlank { fileName.substringBeforeLast('.') },
            fileName = fileName,
            uri = uri,
            system = ConsoleSystem.PSP,
            sizeBytes = size,
            folderUri = null,
            companionUris = emptyList()
        )
    }

    private fun isErrorMessage(message: String): Boolean {
        val value = message.lowercase()
        return "falha" in value || "não foi possível" in value || "incompatível" in value ||
            "recusou" in value || "encerramento" in value || "indisponível" in value ||
            "não está no pacote" in value
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val STATUS_POLL_MS = 800L
        private const val ANALOG_DEADZONE = 0.10f
        private const val MENU_PAUSE = 1
        private const val MENU_CONTROLS = 2
        private const val MENU_STATUS = 3
        private const val MENU_PROFILE = 4
        private const val MENU_GRAPHICS = 5
        private const val MENU_CONTROLS_SETTINGS = 6
        private const val MENU_EXIT = 7
        private const val MENU_SAVE_STATE = 8
        private const val MENU_LOAD_STATE = 9
        private const val MENU_EDIT_START = 10
        private const val MENU_EDIT_DONE = 11
        private const val MENU_EDIT_CANCEL = 12
        private const val MENU_EDIT_BIGGER = 13
        private const val MENU_EDIT_SMALLER = 14
        private const val MENU_EDIT_OPACITY_UP = 15
        private const val MENU_EDIT_OPACITY_DOWN = 16
        private const val MENU_EDIT_TOGGLE_VISIBLE = 17
        private const val MENU_EDIT_PRESETS = 18
        private const val MENU_PERF = 20
        private const val MENU_CHEATS = 21
        private const val REQUEST_CHEAT_DB = 4101
        private const val MENU_EDIT_RESET = 19

        private const val EXTRA_GAME_ID = "psp_game_id"
        private const val EXTRA_GAME_TITLE = "psp_game_title"
        private const val EXTRA_GAME_URI = "psp_game_uri"
        private const val EXTRA_FILE_NAME = "psp_file_name"
        private const val EXTRA_SIZE_BYTES = "psp_size_bytes"

        fun intent(context: Context, game: GameEntry): Intent =
            Intent(context, PSPEmulationActivity::class.java).apply {
                putExtra(EXTRA_GAME_ID, game.id)
                putExtra(EXTRA_GAME_TITLE, game.title)
                putExtra(EXTRA_GAME_URI, game.uri)
                putExtra(EXTRA_FILE_NAME, game.fileName)
                putExtra(EXTRA_SIZE_BYTES, game.sizeBytes)
            }
    }
}
