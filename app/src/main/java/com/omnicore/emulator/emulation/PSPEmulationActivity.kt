package com.omnicore.emulator.emulation

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Bundle
import android.util.Log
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
import android.app.AlertDialog
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    private lateinit var perfView: TextView
    private lateinit var gfxConfig: PSPSettings.Config
    private var perfVisible = false
    private var errorDialog: AlertDialog? = null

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
    @Volatile private var attachedSurfaceGeneration = -1
    @Volatile private var pendingAttachSurfaceGeneration = -1
    private var attachRetryCount = 0
    private var errorDialogShowingAttach = false
    private var storagePaths: PSPStorage.Paths? = null
    @Volatile private var discId: String? = null
    private var preparedRom: File? = null
    @Volatile private var preparationFinished = false
    @Volatile private var attachFailed = false
    private var cheatReapplyRunnable: Runnable? = null

    private val statusPoll = object : Runnable {
        override fun run() {
            if (destroyed || !activityResumed) return
            if (started) {
                val attach = PSPNativeBridge.attachStatus(sessionGeneration)
                val currentSurfaceGen = surfaceGeneration
                if (pendingAttachSurfaceGeneration >= 0 &&
                    pendingAttachSurfaceGeneration != currentSurfaceGen
                ) {
                    pendingAttachSurfaceGeneration = -1
                }
                if (pendingAttachSurfaceGeneration >= 0 &&
                    pendingAttachSurfaceGeneration == currentSurfaceGen &&
                    attach.surfaceGeneration == pendingAttachSurfaceGeneration.toLong()
                ) {
                    when (attach.state) {
                        PSPNativeBridge.AttachState.ATTACHED -> {
                            attachedSurfaceGeneration = attach.surfaceGeneration.toInt()
                            pendingAttachSurfaceGeneration = -1
                            attachFailed = false
                            attachRetryCount = 0
                            if (errorDialogShowingAttach) {
                                errorDialog?.dismiss()
                                errorDialog = null
                                errorDialogShowingAttach = false
                            }
                            syncGameplayInputState()
                            if (!shouldStayPaused()) {
                                setPausedNative(false)
                            }
                        }
                        PSPNativeBridge.AttachState.FAILED -> {
                            handleAttachFailure(attach, showDialogWhenSurfaceMissing = true)
                        }
                        PSPNativeBridge.AttachState.DETACHED -> {
                            handleAttachFailure(attach, showDialogWhenSurfaceMissing = false)
                        }
                        else -> Unit
                    }
                } else if (attach.state == PSPNativeBridge.AttachState.DETACHED &&
                    attachedSurfaceGeneration == currentSurfaceGen &&
                    pendingAttachSurfaceGeneration < 0 &&
                    surfaceReady
                ) {
                    handleAttachFailure(attach, showDialogWhenSurfaceMissing = false)
                }
                if (perfVisible) {
                    val stats = PSPNativeBridge.perfStats()
                    perfView.text = formatFpsOnly(stats)
                }
                if (!PSPNativeBridge.isRunning()) {
                    started = false
                    startFailed = true
                    attachFailed = false
                    attachedSurfaceGeneration = -1
                    pendingAttachSurfaceGeneration = -1
                    errorDialogShowingAttach = false
                    syncGameplayInputState()
                    showFatalDialog(
                        title = "Runtime PSP encerrado",
                        message = PSPNativeBridge.lastMessage().ifBlank { "O emulador PSP parou inesperadamente." },
                        retryAction = {
                            startFailed = false
                            attemptStart()
                        }
                    )
                }
            }
            if (!destroyed && activityResumed) {
                val nextDelay = if (pendingAttachSurfaceGeneration >= 0) ATTACH_POLL_MS else STATUS_POLL_MS
                handler.postDelayed(this, nextDelay)
            }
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

        controls = PSPGamepadOverlayView(this).apply {
            // Keep user gameplay input gated until the native host confirms ATTACHED
            // for the active surfaceGeneration (bootstrap may run its first swap).
            gameplayInputEnabled = false
        }
        root.addView(
            controls,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        perfView = TextView(this).apply {
            text = "-- FPS"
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


    /**
     * Writes the master cheat list to the PPSSPP-native location
     * (saves/PSP/Cheats/<DISCID>.ini) so the core itself loads it at
     * boot with ppsspp_cheats enabled. Also removes stale native
     * files when the list is empty/disabled-only handling is left to
     * the file content (_C0 lines), matching PPSSPP semantics.
     */
    private fun publishNativeCheats(paths: PSPStorage.Paths) {
        val id = discId ?: run {
            Log.w(TAG, "cheats: no disc id, native publish skipped")
            return
        }
        val saved = PSPCheats.load(paths.cheats, id)
        val nativeDir = File(File(paths.saves, "PSP"), "Cheats")
        val ok = PSPCheats.save(nativeDir, id, "", saved)
        Log.i(
            TAG,
            "cheats published id=$id total=${saved.size} " +
                "enabled=${saved.count { it.enabled }} " +
                "file=${File(nativeDir, PSPCheats.iniFileName(id)).absolutePath} ok=$ok"
        )
    }

    private fun prepareGameAsync(game: GameEntry) {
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
                    attemptStart()
                }.onFailure { error ->
                    preparationFailed = true
                    showFatalDialog(
                        title = "Falha na preparação (PSP)",
                        message = error.message ?: error.javaClass.simpleName,
                        retryAction = {
                            preparationFailed = false
                            prepareGameAsync(currentGame)
                        }
                    )
                }
            }
        }
    }

    private fun shouldStayPaused(): Boolean =
        shouldPauseForLifecycle() ||
            pendingAttachSurfaceGeneration >= 0 ||
            attachedSurfaceGeneration != surfaceGeneration

    private fun isActiveSurfaceValid(): Boolean =
        surfaceReady && ::surfaceView.isInitialized && surfaceView.holder.surface.isValid

    private fun isAttachConfirmed(): Boolean =
        started &&
            !destroyed &&
            !attachFailed &&
            isActiveSurfaceValid() &&
            pendingAttachSurfaceGeneration < 0 &&
            attachedSurfaceGeneration == surfaceGeneration

    private fun canAcceptGameplayInput(): Boolean =
        isAttachConfirmed() &&
            activityResumed &&
            !manualPaused &&
            !(::controls.isInitialized && controls.isEditMode())

    private fun canEnterEditMode(): Boolean =
        isAttachConfirmed() && activityResumed

    private fun syncGameplayInputState() {
        val allowInput = canAcceptGameplayInput()
        if (::controls.isInitialized) {
            controls.gameplayInputEnabled = allowInput
            if (!allowInput && !controls.isEditMode()) {
                controls.releaseAll()
            }
        }
        if (!allowInput) {
            PSPNativeBridge.releasePhysicalInput()
        }
    }

    private fun shouldPauseForLifecycle(): Boolean =
        manualPaused ||
            !activityResumed ||
            !isActiveSurfaceValid() ||
            attachFailed ||
            (::controls.isInitialized && controls.isEditMode())

    private fun setPausedNative(paused: Boolean) {
        PSPNativeBridge.setPaused(paused, sessionGeneration)
    }

    private fun attachSurfaceIfNeeded(surface: android.view.Surface, force: Boolean = false): Boolean {
        if (!started || sessionGeneration == 0L || !surface.isValid) return false
        val currentGen = surfaceGeneration
        if (!force && (attachedSurfaceGeneration == currentGen || pendingAttachSurfaceGeneration == currentGen)) {
            return true
        }
        val queued = PSPNativeBridge.attachSurface(surface, sessionGeneration, currentGen.toLong())
        if (currentGen != surfaceGeneration) {
            return false
        }
        if (queued) {
            // Confirm attachedSurfaceGeneration only after the native EGL attach succeeds.
            pendingAttachSurfaceGeneration = currentGen
            attachFailed = false
            syncGameplayInputState()
            handler.removeCallbacks(statusPoll)
            handler.postDelayed(statusPoll, ATTACH_POLL_MS)
        } else {
            pendingAttachSurfaceGeneration = -1
            attachedSurfaceGeneration = -1
            attachFailed = true
            setPausedNative(true)
            syncGameplayInputState()
            errorDialogShowingAttach = true
            showFatalDialog(
                title = "Erro na superfície gráfica (PSP)",
                message = "Não foi possível retomar a superfície gráfica.",
                retryAction = { retryAttachSurface() }
            )
        }
        return queued
    }

    private fun retryAttachSurface() {
        if (destroyed || !started) return
        attachFailed = false
        attachRetryCount = 0
        errorDialogShowingAttach = false
        if (surfaceReady && ::surfaceView.isInitialized && surfaceView.holder.surface.isValid) {
            attachSurfaceIfNeeded(surfaceView.holder.surface, force = true)
        } else {
            Toast.makeText(this, "Superfície gráfica ainda indisponível.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleAttachFailure(
        attach: PSPNativeBridge.AttachStatus,
        showDialogWhenSurfaceMissing: Boolean
    ) {
        pendingAttachSurfaceGeneration = -1
        attachedSurfaceGeneration = -1
        setPausedNative(true)
        syncGameplayInputState()
        val surfaceValid = isActiveSurfaceValid()
        if (surfaceValid && attachRetryCount < MAX_ATTACH_RETRIES) {
            attachRetryCount++
            attachSurfaceIfNeeded(surfaceView.holder.surface, force = true)
        } else if (surfaceValid || showDialogWhenSurfaceMissing) {
            attachFailed = true
            errorDialogShowingAttach = true
            showFatalDialog(
                title = "Erro na superfície gráfica (PSP)",
                message = buildAttachErrorMessage(attach),
                retryAction = { retryAttachSurface() }
            )
        }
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
        attachFailed = false
        attachRetryCount = 0
        pendingAttachSurfaceGeneration = -1
        errorDialogShowingAttach = false
        val startSurfaceGen = surfaceGeneration
        worker.execute {
            var generation = 0L
            var startMessage = ""
            var failure = ""
            try {
                if (!PSPNativeBridge.hasCore()) {
                    failure = "PPSSPP v2.0.2 não está no pacote. Verifique a compilação do core."
                } else if (surface.isValid) {
                    // Alpha 12: publish the saved cheat list to the
                    // PPSSPP-native per-game file BEFORE the core boots.
                    // retro_cheat_set during startup runs before the
                    // loader fills DISC_ID, so PPSSPP 2.0.2 writes to a
                    // fake-ID file and the cheats never apply (the bug
                    // behind "imported outside the game, does nothing").
                    // The native __CheatStart parses this file at boot.
                    publishNativeCheats(paths)
                    val startResult = PSPNativeBridge.startSession(
                        surface = surface,
                        romPath = rom.absolutePath,
                        systemDir = paths.system.absolutePath,
                        saveDir = paths.saves.absolutePath,
                        internalResolution = smartProfile.internalResolution,
                        coreOptions = gfxConfig.coreOptions(smartProfile.internalResolution),
                        surfaceGeneration = startSurfaceGen.toLong()
                    )
                    generation = startResult.generation
                    startMessage = startResult.message
                    if (generation == 0L) failure = startResult.message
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
                startMessage = ""
            }
            if (generation != 0L) {
                sessionGeneration = generation
                // Surface may have been destroyed while the core loaded
                // (file picker/minimize race): detach and keep the
                // session alive instead of stopping and reloading.
                if (!surfaceReady || surfaceGeneration != startSurfaceGen) {
                    attachedSurfaceGeneration = -1
                    pendingAttachSurfaceGeneration = -1
                    if (!surfaceReady) {
                        PSPNativeBridge.detachSurface(generation, surfaceGeneration.toLong())
                    }
                    // Never leave the stale initial window running; runOnUiThread will
                    // attach the replacement surface (which confirms EGL while paused).
                    PSPNativeBridge.setPaused(true, generation)
                } else {
                    // Wait for the native emulation loop to confirm the first
                    // eglSwapBuffers before marking this surface attached.
                    attachedSurfaceGeneration = -1
                    if (shouldPauseForLifecycle()) {
                        PSPNativeBridge.setPaused(true, generation)
                    }
                }
                // Belt and braces: reapply through the libretro API
                // only after the core had time to finish booting, so
                // GetDiscID() is real. Delayed, never at startup.
                val id = discId
                val cheatPaths = storagePaths
                if (id != null && cheatPaths != null) {
                    val saved = PSPCheats.load(cheatPaths.cheats, id)
                    if (saved.isNotEmpty()) {
                        val gen = generation
                        val runnable = Runnable {
                            cheatReapplyRunnable = null
                            if (!destroyed && started && sessionGeneration == gen) {
                                val ok = PSPNativeBridge.applyCheats(
                                    saved.map { it.enabled to it.codeString() }, gen
                                )
                                Log.i(TAG, "cheats reapplied post-boot id=$id " +
                                    "total=${saved.size} enabled=${saved.count { it.enabled }} ok=$ok")
                            }
                        }
                        handler.post {
                            if (!destroyed && sessionGeneration == gen) {
                                cancelCheatReapply()
                                cheatReapplyRunnable = runnable
                                handler.postDelayed(runnable, CHEAT_REAPPLY_DELAY_MS)
                            }
                        }
                    }
                }
            }

            runOnUiThread {
                startupInProgress = false
                if (destroyed) return@runOnUiThread
                started = generation != 0L
                if (started) {
                    startFailed = false
                    val holderSurfaceValid = ::surfaceView.isInitialized && surfaceView.holder.surface.isValid
                    if (surfaceReady && holderSurfaceValid &&
                        surfaceGeneration == startSurfaceGen &&
                        attachedSurfaceGeneration != startSurfaceGen &&
                        pendingAttachSurfaceGeneration < 0
                    ) {
                        val attach = PSPNativeBridge.attachStatus(generation)
                        when {
                            attach.state == PSPNativeBridge.AttachState.ATTACHED &&
                                attach.surfaceGeneration == startSurfaceGen.toLong() -> {
                                attachedSurfaceGeneration = startSurfaceGen
                                pendingAttachSurfaceGeneration = -1
                                attachFailed = false
                                attachRetryCount = 0
                                syncGameplayInputState()
                                setPausedNative(shouldStayPaused())
                            }
                            attach.state == PSPNativeBridge.AttachState.FAILED -> {
                                handleAttachFailure(attach, showDialogWhenSurfaceMissing = true)
                            }
                            attach.state == PSPNativeBridge.AttachState.DETACHED -> {
                                handleAttachFailure(attach, showDialogWhenSurfaceMissing = false)
                            }
                            else -> {
                                // Native startup bootstrap only promotes Pending -> Attached
                                // after its first api_.run() + eglSwapBuffers() on the active
                                // startSurfaceGen (psp_libretro_host.cpp:2049-2108). Keep
                                // paused if lifecycle/surface requires it; otherwise allow
                                // the bootstrap swap to run WITHOUT user input or edit mode
                                // until the active generation confirms ATTACHED.
                                pendingAttachSurfaceGeneration = startSurfaceGen
                                syncGameplayInputState()
                                setPausedNative(shouldPauseForLifecycle() || !holderSurfaceValid)
                                handler.removeCallbacks(statusPoll)
                                handler.postDelayed(statusPoll, ATTACH_POLL_MS)
                            }
                        }
                    } else if (surfaceReady && holderSurfaceValid &&
                        surfaceGeneration != attachedSurfaceGeneration
                    ) {
                        setPausedNative(true)
                        syncGameplayInputState()
                        attachSurfaceIfNeeded(surfaceView.holder.surface)
                    } else {
                        attachedSurfaceGeneration = -1
                        pendingAttachSurfaceGeneration = -1
                        setPausedNative(true)
                        syncGameplayInputState()
                    }
                } else {
                    startFailed = true
                    attachFailed = false
                    attachedSurfaceGeneration = -1
                    pendingAttachSurfaceGeneration = -1
                    errorDialogShowingAttach = false
                    syncGameplayInputState()
                    showFatalDialog(
                        title = "Falha ao iniciar PSP",
                        message = failure.ifBlank { "Confira a imagem e os assets PPSSPP." },
                        retryAction = {
                            startFailed = false
                            attemptStart()
                        }
                    )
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
                val editAllowed = canEnterEditMode()
                val editLabel = when {
                    editAllowed -> "Editar controles"
                    pendingAttachSurfaceGeneration >= 0 -> "Editar controles (aguardando vídeo…)"
                    else -> "Editar controles (indisponível)"
                }
                menu.add(0, MENU_EDIT_START, 3, editLabel).apply {
                    isEnabled = editAllowed
                }
                menu.add(0, MENU_CONTROLS, 4, if (controlsVisible) "Ocultar controles touch" else "Mostrar controles touch")
                menu.add(
                    0, MENU_PERF, 6,
                    if (perfVisible) "Ocultar FPS"
                    else "Mostrar FPS"
                )
                menu.add(0, MENU_EXIT, 7, "Sair do jogo")
            }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_PAUSE -> {
                        manualPaused = !manualPaused
                        controls.releaseAll()
                        PSPNativeBridge.releasePhysicalInput()
                        syncGameplayInputState()
                        if (started) setPausedNative(shouldStayPaused())
                        Toast.makeText(
                            this@PSPEmulationActivity,
                            if (manualPaused) "PSP pausado" else "PSP continuando",
                            Toast.LENGTH_SHORT
                        ).show()
                        true
                    }
                    MENU_SAVE_STATE -> { showStateSlots(save = true); true }
                    MENU_LOAD_STATE -> { showStateSlots(save = false); true }
                    MENU_EDIT_START -> {
                        if (!canEnterEditMode()) {
                            Toast.makeText(
                                this@PSPEmulationActivity,
                                "Aguarde a superfície de vídeo confirmar para editar os controles.",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@setOnMenuItemClickListener true
                        }
                        controlsVisible = true
                        controls.visibility = View.VISIBLE
                        controls.setEditMode(true)
                        syncGameplayInputState()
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
                        syncGameplayInputState()
                        if (started) setPausedNative(shouldStayPaused())
                        Toast.makeText(this@PSPEmulationActivity, "Layout dos controles salvo.", Toast.LENGTH_SHORT).show()
                        true
                    }
                    MENU_EDIT_CANCEL -> {
                        controls.cancelEditMode()
                        syncGameplayInputState()
                        if (started) setPausedNative(shouldStayPaused())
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
                    MENU_PERF -> {
                        perfVisible = !perfVisible
                        PSPSettings.savePerfMeter(this@PSPEmulationActivity, perfVisible)
                        perfView.visibility = if (perfVisible) View.VISIBLE else View.GONE
                        if (perfVisible) perfView.text = "-- FPS"
                        true
                    }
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
                syncGameplayInputState()
                if (started && !destroyed) {
                    setPausedNative(shouldStayPaused())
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isGamepadSource(event.source)) {
            if (!canAcceptGameplayInput()) {
                return super.dispatchKeyEvent(event)
            }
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
            if (!canAcceptGameplayInput()) {
                return super.onGenericMotionEvent(event)
            }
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
        attachRetryCount = 0
        if (started && sessionGeneration != 0L) {
            attachSurfaceIfNeeded(holder.surface)
        } else {
            startFailed = false
            attemptStart()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = holder.surface.isValid
        if (started && sessionGeneration != 0L) {
            attachSurfaceIfNeeded(holder.surface)
        } else {
            attemptStart()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceGeneration++
        surfaceReady = false
        attachedSurfaceGeneration = -1
        pendingAttachSurfaceGeneration = -1
        attachRetryCount = 0
        // Opening the cheat.db file picker (or minimizing) destroys the
        // surface but must NOT stop the core: detach and pause, keep
        // the session alive. Only a real exit (onDestroy) stops it.
        if (started && !destroyed && !isFinishing) {
            PSPNativeBridge.detachSurface(sessionGeneration, surfaceGeneration.toLong())
            setPausedNative(true)
        }
        syncGameplayInputState()
    }

    override fun onPause() {
        activityResumed = false
        handler.removeCallbacks(statusPoll)
        syncGameplayInputState()
        if (started) setPausedNative(true)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        enterImmersiveMode()
        handler.removeCallbacks(statusPoll)
        handler.post(statusPoll)
        if (started && sessionGeneration != 0L) {
            if (surfaceReady && ::surfaceView.isInitialized) {
                attachSurfaceIfNeeded(surfaceView.holder.surface)
            }
            syncGameplayInputState()
            if (pendingAttachSurfaceGeneration < 0) {
                setPausedNative(shouldStayPaused())
            }
        } else if (::surfaceView.isInitialized) {
            startFailed = false
            syncGameplayInputState()
            attemptStart()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    override fun onDestroy() {
        destroyed = true
        errorDialog?.dismiss()
        errorDialog = null
        cancelCheatReapply()
        handler.removeCallbacks(statusPoll)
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

    private fun showFatalDialog(title: String, message: String, retryAction: (() -> Unit)? = null) {
        if (destroyed || isFinishing) return
        errorDialog?.dismiss()
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Fechar", null)
        if (retryAction != null) {
            builder.setPositiveButton("Tentar de novo") { _, _ -> retryAction() }
        }
        errorDialog = builder.show()
    }

    private fun formatFpsOnly(stats: String): String {
        val match = FPS_REGEX.find(stats) ?: return "-- FPS"
        return "${match.groupValues[1].replace(',', '.')} FPS"
    }

    private fun cancelCheatReapply() {
        cheatReapplyRunnable?.let { handler.removeCallbacks(it) }
        cheatReapplyRunnable = null
    }

    private fun buildAttachErrorMessage(status: PSPNativeBridge.AttachStatus): String {
        val base = status.error.ifBlank { "Não foi possível recriar a superfície gráfica." }
        return if (status.eglError != 0) "$base (EGL 0x${status.eglError.toString(16)})" else base
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "OmniCore-PSP"
        private val FPS_REGEX = Regex("""([0-9]+(?:[.,][0-9]+)?)\s*FPS""", RegexOption.IGNORE_CASE)
        private const val CHEAT_REAPPLY_DELAY_MS = 6000L
        private const val STATUS_POLL_MS = 800L
        private const val ATTACH_POLL_MS = 150L
        private const val MAX_ATTACH_RETRIES = 3
        private const val ANALOG_DEADZONE = 0.10f
        private const val MENU_PAUSE = 1
        private const val MENU_CONTROLS = 2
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
