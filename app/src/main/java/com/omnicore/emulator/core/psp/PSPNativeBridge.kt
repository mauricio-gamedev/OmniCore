package com.omnicore.emulator.core.psp

import android.view.Surface
import java.io.File

/** JNI boundary loaded only in the PSP-owned Android process. */
object PSPNativeBridge {
    private val runtimeLoaded: Boolean = runCatching {
        System.loadLibrary("omnicore_psp_runtime")
        true
    }.getOrDefault(false)

    @Volatile private var cachedCoreAvailable: Boolean? = null
    private val inputLock = Any()
    private val touchButtons = BooleanArray(16)
    private val physicalHolds = Array(16) { linkedSetOf<String>() }
    private val physicalAnalog = linkedMapOf<Int, Pair<Float, Float>>()
    private var touchAnalogX = 0f
    private var touchAnalogY = 0f
    // Last values actually published to native code; touch move events can
    // fire far more often than the emulated state changes, so identical
    // values never cross JNI again.
    private val publishedButtons = BooleanArray(16)
    private var publishedAnalogX = Int.MIN_VALUE
    private var publishedAnalogY = Int.MIN_VALUE

    fun hasCore(): Boolean {
        if (!runtimeLoaded) return false
        cachedCoreAvailable?.let { return it }
        return synchronized(this) {
            cachedCoreAvailable ?: runCatching { nativeHasCore() }
                .getOrDefault(false)
                .also { cachedCoreAvailable = it }
        }
    }

    fun runtimeInfo(): String =
        if (!runtimeLoaded) "Runtime PSP indisponível"
        else runCatching { nativeRuntimeInfo() }.getOrDefault("Runtime PSP carregado")

    /**
     * Starts a session; returns its generation (>0) or 0 on failure.
     * Every session-scoped call carries the generation so a previous
     * Activity can never stop/pause/disturb a newer session.
     */
    data class StartResult(val generation: Long, val message: String)

    fun startSession(
        surface: Surface,
        romPath: String,
        systemDir: String,
        saveDir: String,
        internalResolution: Int = 1,
        coreOptions: String = "",
        surfaceGeneration: Long
    ): StartResult {
        if (!runtimeLoaded) {
            return StartResult(0L, "Runtime PSP indisponível neste pacote.")
        }
        if (!surface.isValid) {
            return StartResult(0L, "A superfície gráfica do PSP não está válida.")
        }
        if (romPath.isBlank() || !File(romPath).isFile) {
            return StartResult(0L, "Imagem PSP não encontrada para esta tentativa.")
        }
        if (systemDir.isBlank() || saveDir.isBlank()) {
            return StartResult(0L, "Diretórios de sistema ou save do PSP inválidos.")
        }
        val generation = try {
            nativeStart(
                surface, romPath, systemDir, saveDir,
                internalResolution.coerceIn(1, 2), coreOptions, surfaceGeneration
            )
        } catch (error: Throwable) {
            val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            return StartResult(0L, "Erro JNI ao iniciar o PPSSPP: $detail")
        }
        val nativeMessage = runCatching { nativeLastMessage() }.getOrDefault("").trim()
        if (generation == 0L) {
            val message = nativeMessage
                .takeIf { it.isNotBlank() && it != "OmniCore PSP runtime parado" }
                ?: "Falha ao iniciar o PPSSPP nesta tentativa."
            return StartResult(0L, message)
        }
        return StartResult(generation, nativeMessage.ifBlank { "PPSSPP iniciado." })
    }

    fun start(
        surface: Surface,
        romPath: String,
        systemDir: String,
        saveDir: String,
        internalResolution: Int = 1,
        coreOptions: String = "",
        surfaceGeneration: Long
    ): Long = startSession(
        surface, romPath, systemDir, saveDir, internalResolution, coreOptions, surfaceGeneration
    ).generation

    /**
     * Structured result of the asynchronous native EGL surface attach.
     */
    enum class AttachState(val code: Int) {
        IDLE(0),
        PENDING(1),
        ATTACHED(2),
        FAILED(3),
        DETACHED(4);

        companion object {
            fun fromCode(code: Int): AttachState =
                entries.firstOrNull { it.code == code } ?: IDLE
        }
    }

    data class AttachStatus(
        val state: AttachState,
        val surfaceGeneration: Long,
        val eglError: Int,
        val error: String
    )

    /**
     * Queues a new Android surface for the running session (returning
     * from the cheat.db picker, minimizing, ...). The core, EGL context
     * and game state survive; only the EGL window surface is swapped.
     */
    fun attachSurface(surface: Surface, generation: Long, surfaceGeneration: Long): Boolean =
        runtimeLoaded && generation != 0L && surface.isValid &&
            runCatching { nativeAttachSurface(surface, generation, surfaceGeneration) }
                .getOrDefault(false)

    fun attachStatus(generation: Long): AttachStatus {
        if (!runtimeLoaded || generation == 0L) {
            return AttachStatus(AttachState.IDLE, 0L, 0, "")
        }
        val raw = runCatching { nativeAttachStatus(generation) }.getOrDefault("")
        val parts = raw.split('|', limit = 4)
        if (parts.size < 3) {
            return AttachStatus(AttachState.IDLE, 0L, 0, "")
        }
        return AttachStatus(
            state = AttachState.fromCode(parts[0].toIntOrNull() ?: 0),
            surfaceGeneration = parts[1].toLongOrNull() ?: 0L,
            eglError = parts[2].toIntOrNull(16) ?: 0,
            error = parts.getOrNull(3).orEmpty()
        )
    }

    /** Queues surface detach; the session stays alive, paused. */
    fun detachSurface(generation: Long, surfaceGeneration: Long) {
        if (runtimeLoaded && generation != 0L) {
            runCatching { nativeDetachSurface(generation, surfaceGeneration) }
        }
    }

    /**
     * Applies live core options ("key=value;...") to the running game.
     * Resolution and other restart-only options are ignored by the host.
     */
    fun updateCoreOptions(coreOptions: String, generation: Long) {
        if (runtimeLoaded && generation != 0L && coreOptions.isNotBlank()) {
            runCatching { nativeUpdateCoreOptions(generation, coreOptions) }
        }
    }

    /** Real presented FPS / frame-time summary for the perf meter. */
    fun perfStats(): String =
        if (!runtimeLoaded) ""
        else runCatching { nativePerfStats() }.getOrDefault("")

    fun stop(generation: Long) {
        synchronized(inputLock) {
            publishedButtons.fill(false)
            publishedAnalogX = Int.MIN_VALUE
            publishedAnalogY = Int.MIN_VALUE
        }
        if (runtimeLoaded && generation != 0L) {
            runCatching { nativeStop(generation) }
        }
    }

    /**
     * Blocking savestate request; executed by the native host on the
     * emulation thread between frames. Call from a worker thread only.
     */
    fun saveState(path: String, generation: Long): Boolean =
        runtimeLoaded && generation != 0L && path.isNotBlank() &&
            runCatching { nativeSaveState(generation, path) }.getOrDefault(false)

    fun loadState(path: String, generation: Long): Boolean =
        runtimeLoaded && generation != 0L && path.isNotBlank() &&
            runCatching { nativeLoadState(generation, path) }.getOrDefault(false)

    /**
     * Blocking CWCheat application via the core's retro_cheat_set API,
     * executed on the emulation thread between frames. Each cheat is
     * (enabled, "_L 0xADDR 0xVALUE _L ..."). Worker thread only.
     */
    fun applyCheats(cheats: List<Pair<Boolean, String>>, generation: Long): Boolean {
        if (!runtimeLoaded || generation == 0L) return false
        val encoded = cheats.joinToString("\n") { (enabled, code) ->
            (if (enabled) "1" else "0") + "\t" + code
        }
        return runCatching { nativeApplyCheats(generation, encoded) }.getOrDefault(false)
    }

    fun setPaused(paused: Boolean, generation: Long) {
        if (runtimeLoaded && generation != 0L) {
            runCatching { nativeSetPaused(generation, paused) }
        }
    }

    fun isRunning(): Boolean =
        runtimeLoaded && runCatching { nativeIsRunning() }.getOrDefault(false)

    fun lastMessage(): String =
        if (!runtimeLoaded) "Runtime PSP indisponível"
        else runCatching { nativeLastMessage() }.getOrDefault("Não foi possível ler o status do runtime PSP.")

    /** Touch-originated button state. Other input sources are OR-combined. */
    fun setButton(retroPadId: Int, pressed: Boolean) {
        if (!runtimeLoaded || retroPadId !in 0..15) return
        synchronized(inputLock) {
            touchButtons[retroPadId] = pressed
            publishButtonLocked(retroPadId)
        }
    }

    fun setPhysicalButton(retroPadId: Int, deviceId: Int, keyCode: Int, pressed: Boolean) {
        if (!runtimeLoaded || retroPadId !in 0..15) return
        synchronized(inputLock) {
            val token = "key:$deviceId:$keyCode"
            if (pressed) physicalHolds[retroPadId].add(token) else physicalHolds[retroPadId].remove(token)
            publishButtonLocked(retroPadId)
        }
    }

    fun setPhysicalHat(deviceId: Int, x: Float, y: Float) {
        if (!runtimeLoaded) return
        synchronized(inputLock) {
            setPhysicalHoldLocked(6, "hat:$deviceId:left", x < -0.5f)
            setPhysicalHoldLocked(7, "hat:$deviceId:right", x > 0.5f)
            setPhysicalHoldLocked(4, "hat:$deviceId:up", y < -0.5f)
            setPhysicalHoldLocked(5, "hat:$deviceId:down", y > 0.5f)
        }
    }

    fun setAnalog(x: Float, y: Float) {
        if (!runtimeLoaded) return
        synchronized(inputLock) {
            touchAnalogX = x.coerceIn(-1f, 1f)
            touchAnalogY = y.coerceIn(-1f, 1f)
            publishAnalogLocked()
        }
    }

    fun setPhysicalAnalog(deviceId: Int, x: Float, y: Float) {
        if (!runtimeLoaded) return
        synchronized(inputLock) {
            physicalAnalog[deviceId] = x.coerceIn(-1f, 1f) to y.coerceIn(-1f, 1f)
            publishAnalogLocked()
        }
    }

    fun releasePhysicalInput() {
        if (!runtimeLoaded) return
        synchronized(inputLock) {
            physicalHolds.forEach { it.clear() }
            physicalAnalog.clear()
            for (id in 0..15) publishButtonLocked(id)
            publishAnalogLocked()
        }
    }

    private fun setPhysicalHoldLocked(id: Int, token: String, pressed: Boolean) {
        if (pressed) physicalHolds[id].add(token) else physicalHolds[id].remove(token)
        publishButtonLocked(id)
    }

    private fun publishButtonLocked(id: Int) {
        val pressed = touchButtons[id] || physicalHolds[id].isNotEmpty()
        if (publishedButtons[id] == pressed) return
        publishedButtons[id] = pressed
        nativeSetButton(id, pressed)
    }

    private fun publishAnalogLocked() {
        val active = physicalAnalog.values.firstOrNull { it.first * it.first + it.second * it.second > 0.0001f }
        val x = active?.first ?: touchAnalogX
        val y = active?.second ?: touchAnalogY
        // The core reads a 16-bit axis; quantize to 1/512 steps so micro
        // jitter in touch move events does not spam JNI.
        val quantizedX = (x * 512).toInt()
        val quantizedY = (y * 512).toInt()
        if (quantizedX == publishedAnalogX && quantizedY == publishedAnalogY) return
        publishedAnalogX = quantizedX
        publishedAnalogY = quantizedY
        nativeSetAnalog(x, y)
    }

    private external fun nativeHasCore(): Boolean
    private external fun nativeRuntimeInfo(): String
    private external fun nativeStart(
        surface: Surface, romPath: String, systemDir: String, saveDir: String,
        internalResolution: Int, coreOptions: String, surfaceGeneration: Long
    ): Long
    private external fun nativeAttachSurface(surface: Surface, generation: Long, surfaceGeneration: Long): Boolean
    private external fun nativeAttachStatus(generation: Long): String
    private external fun nativeDetachSurface(generation: Long, surfaceGeneration: Long)
    private external fun nativeUpdateCoreOptions(generation: Long, coreOptions: String)
    private external fun nativePerfStats(): String
    private external fun nativeStop(generation: Long)
    private external fun nativeSetPaused(generation: Long, paused: Boolean)
    private external fun nativeIsRunning(): Boolean
    private external fun nativeLastMessage(): String
    private external fun nativeSetButton(button: Int, pressed: Boolean)
    private external fun nativeSetAnalog(x: Float, y: Float)
    private external fun nativeSaveState(generation: Long, path: String): Boolean
    private external fun nativeLoadState(generation: Long, path: String): Boolean
    private external fun nativeApplyCheats(generation: Long, encoded: String): Boolean
}
