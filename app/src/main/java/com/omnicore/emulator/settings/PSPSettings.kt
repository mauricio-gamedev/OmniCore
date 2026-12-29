package com.omnicore.emulator.settings

import android.content.Context

/** PSP-only persisted preferences; never shared with other console runtimes. */
object PSPSettings {
    private const val PREFS = "psp_settings"
    private const val KEY_INTERNAL_RESOLUTION = "internal_resolution"
    private const val KEY_CONTROL_OPACITY = "control_opacity"
    private const val KEY_CONTROL_SIZE = "control_size"
    private const val KEY_SMART_OPACITY = "smart_opacity"
    private const val KEY_CONTROL_LAYOUT = "control_layout_v2"
    private const val KEY_ANALOG_DEADZONE = "analog_deadzone"
    private const val KEY_ANALOG_SENSITIVITY = "analog_sensitivity"
    private const val KEY_VIBRATION = "vibration_intensity"
    private const val KEY_PRESET = "control_preset"
    private const val KEY_ANALOG_FLOATING = "analog_floating"
    private const val KEY_PERF_METER = "perf_meter"

    // Graphics/performance configuration (Phase 3), mirroring the PS2
    // settings system: named presets plus a fully manual Custom mode.
    // Every value below maps to a real PPSSPP 2.0.2 libretro core option
    // (verified against libretro/libretro_core_options.h at tag v2.0.2);
    // options removed upstream or requiring Vulkan are never offered.
    private const val KEY_GFX_PRESET = "gfx_preset"
    private const val KEY_TEXTURE_FILTERING = "texture_filtering"
    private const val KEY_ANISOTROPIC = "anisotropic_filtering"
    private const val KEY_SMART_2D = "smart_2d_filtering"
    private const val KEY_LOWER_EFFECTS = "lower_resolution_effects"
    private const val KEY_SKIP_BUFFER = "skip_buffer_effects"
    private const val KEY_SKIP_READBACKS = "skip_gpu_readbacks"
    private const val KEY_FAST_MEMORY = "fast_memory"
    private const val KEY_IO_TIMING = "io_timing"
    private const val KEY_CACHE_ISO = "cache_iso"
    private const val KEY_INFLIGHT = "inflight_frames"
    private const val KEY_FRAME_DUPLICATION = "frame_duplication"
    private const val KEY_LOW_LATENCY = "low_latency_timing"

    enum class GfxPreset(val storage: String, val label: String, val subtitle: String) {
        PERFORMANCE(
            "performance", "Desempenho",
            "Resolução 1×, sem anisotrópico, efeitos em resolução menor e hacks de velocidade"
        ),
        BALANCED(
            "balanced", "Equilibrado",
            "Resolução automática, anisotrópico 2× (o padrão do núcleo é 16×) e 2D inteligente"
        ),
        QUALITY(
            "quality", "Qualidade",
            "Resolução 2×, filtragem máxima e anisotrópico 8×"
        ),
        CUSTOM("custom", "Personalizado", "Ajustes manuais de gráficos e desempenho")
    }

    /** Texture filtering values are the exact PPSSPP core-option strings. */
    enum class TextureFiltering(val coreValue: String, val label: String) {
        AUTO("Auto", "Automática"),
        NEAREST("Nearest", "Nearest (pixelada, mais leve)"),
        LINEAR("Linear", "Linear (suave)"),
        AUTO_MAX("Auto max quality", "Automática, qualidade máxima")
    }

    enum class LowerEffects(val coreValue: String, val label: String) {
        DISABLED("disabled", "Desativado"),
        SAFE("Safe", "Seguro"),
        BALANCED("Balanced", "Equilibrado"),
        AGGRESSIVE("Aggressive", "Agressivo")
    }

    enum class IoTiming(val coreValue: String, val label: String) {
        FAST("Fast", "Rápido"),
        HOST("Host", "Host"),
        SIMULATE_UMD("Simulate UMD delays", "Simular atrasos do UMD")
    }

    data class Config(
        val preset: GfxPreset,
        /** 0 = automatic (smart profile), 1 = 480×272, 2 = 960×544. */
        val resolutionMode: Int,
        val textureFiltering: TextureFiltering,
        /** 0 = off, otherwise 2/4/8/16. */
        val anisotropic: Int,
        val smart2dFiltering: Boolean,
        val lowerEffects: LowerEffects,
        val skipBufferEffects: Boolean,
        val skipGpuReadbacks: Boolean,
        val fastMemory: Boolean,
        val ioTiming: IoTiming,
        val cacheIsoInRam: Boolean,
        /** 0 = no buffer, 1/2 = buffered graphics commands. */
        val inflightFrames: Int,
        val frameDuplication: Boolean,
        val lowLatencyTiming: Boolean
    ) {
        /**
         * Encodes the config as "key=value;..." libretro core options for
         * the native host. [resolvedResolution] is the final 1×/2× scale
         * after the smart profile decides the automatic mode. Frame skip
         * is never encoded here; the host forces it disabled.
         */
        fun coreOptions(resolvedResolution: Int): String {
            val scale = resolvedResolution.coerceIn(1, 2)
            fun bool(value: Boolean) = if (value) "enabled" else "disabled"
            return listOf(
                "ppsspp_internal_resolution=${480 * scale}x${272 * scale}",
                "ppsspp_texture_filtering=${textureFiltering.coreValue}",
                "ppsspp_texture_anisotropic_filtering=" +
                    if (anisotropic == 0) "disabled" else "${anisotropic}x",
                "ppsspp_smart_2d_texture_filtering=${bool(smart2dFiltering)}",
                "ppsspp_lower_resolution_for_effects=${lowerEffects.coreValue}",
                "ppsspp_skip_buffer_effects=${bool(skipBufferEffects)}",
                "ppsspp_skip_gpu_readbacks=${bool(skipGpuReadbacks)}",
                "ppsspp_fast_memory=${bool(fastMemory)}",
                "ppsspp_io_timing_method=${ioTiming.coreValue}",
                "ppsspp_cache_iso=${bool(cacheIsoInRam)}",
                "ppsspp_inflight_frames=" + when (inflightFrames) {
                    0 -> "No buffer"
                    1 -> "Up to 1"
                    else -> "Up to 2"
                },
                "ppsspp_frame_duplication=${bool(frameDuplication)}",
                "ppsspp_force_lag_sync=${bool(lowLatencyTiming)}"
            ).joinToString(";")
        }
    }

    private fun presetConfig(preset: GfxPreset): Config = when (preset) {
        GfxPreset.PERFORMANCE -> Config(
            preset = preset,
            resolutionMode = 1,
            textureFiltering = TextureFiltering.AUTO,
            anisotropic = 0,
            smart2dFiltering = true,
            lowerEffects = LowerEffects.BALANCED,
            skipBufferEffects = true,
            skipGpuReadbacks = true,
            fastMemory = true,
            ioTiming = IoTiming.FAST,
            cacheIsoInRam = false,
            inflightFrames = 0,
            frameDuplication = true,
            lowLatencyTiming = false
        )
        GfxPreset.QUALITY -> Config(
            preset = preset,
            resolutionMode = 2,
            textureFiltering = TextureFiltering.AUTO_MAX,
            anisotropic = 8,
            smart2dFiltering = true,
            lowerEffects = LowerEffects.DISABLED,
            skipBufferEffects = false,
            skipGpuReadbacks = false,
            fastMemory = true,
            ioTiming = IoTiming.FAST,
            cacheIsoInRam = false,
            inflightFrames = 1,
            frameDuplication = true,
            lowLatencyTiming = false
        )
        // Balanced keeps the pre-Phase-3 behavior except anisotropic
        // filtering: the PPSSPP default is 16x, which costs fill rate on
        // every textured surface; 2x keeps most of the visual gain.
        GfxPreset.BALANCED, GfxPreset.CUSTOM -> Config(
            preset = GfxPreset.BALANCED,
            resolutionMode = 0,
            textureFiltering = TextureFiltering.AUTO,
            anisotropic = 2,
            smart2dFiltering = true,
            lowerEffects = LowerEffects.DISABLED,
            skipBufferEffects = false,
            skipGpuReadbacks = false,
            fastMemory = true,
            ioTiming = IoTiming.FAST,
            cacheIsoInRam = false,
            inflightFrames = 1,
            frameDuplication = true,
            lowLatencyTiming = false
        )
    }

    fun gfxPreset(context: Context): GfxPreset {
        val raw = prefs(context).getString(KEY_GFX_PRESET, null)
        if (raw != null) {
            return GfxPreset.entries.firstOrNull { it.storage == raw } ?: GfxPreset.BALANCED
        }
        // Migration: a manually chosen resolution from before Phase 3 was
        // an explicit choice, so it becomes a Custom config keeping it.
        return if (internalResolution(context) != 0) GfxPreset.CUSTOM else GfxPreset.BALANCED
    }

    fun resolveConfig(context: Context): Config {
        val preset = gfxPreset(context)
        if (preset != GfxPreset.CUSTOM) return presetConfig(preset)
        val storage = prefs(context)
        val fallback = presetConfig(GfxPreset.BALANCED)
        return Config(
            preset = GfxPreset.CUSTOM,
            resolutionMode = internalResolution(context),
            textureFiltering = TextureFiltering.entries.firstOrNull {
                it.coreValue == storage.getString(KEY_TEXTURE_FILTERING, fallback.textureFiltering.coreValue)
            } ?: fallback.textureFiltering,
            anisotropic = storage.getInt(KEY_ANISOTROPIC, fallback.anisotropic)
                .let { if (it in intArrayOf(0, 2, 4, 8, 16)) it else fallback.anisotropic },
            smart2dFiltering = storage.getBoolean(KEY_SMART_2D, fallback.smart2dFiltering),
            lowerEffects = LowerEffects.entries.firstOrNull {
                it.coreValue == storage.getString(KEY_LOWER_EFFECTS, fallback.lowerEffects.coreValue)
            } ?: fallback.lowerEffects,
            skipBufferEffects = storage.getBoolean(KEY_SKIP_BUFFER, fallback.skipBufferEffects),
            skipGpuReadbacks = storage.getBoolean(KEY_SKIP_READBACKS, fallback.skipGpuReadbacks),
            fastMemory = storage.getBoolean(KEY_FAST_MEMORY, fallback.fastMemory),
            ioTiming = IoTiming.entries.firstOrNull {
                it.coreValue == storage.getString(KEY_IO_TIMING, fallback.ioTiming.coreValue)
            } ?: fallback.ioTiming,
            cacheIsoInRam = storage.getBoolean(KEY_CACHE_ISO, fallback.cacheIsoInRam),
            inflightFrames = storage.getInt(KEY_INFLIGHT, fallback.inflightFrames).coerceIn(0, 2),
            frameDuplication = storage.getBoolean(KEY_FRAME_DUPLICATION, fallback.frameDuplication),
            lowLatencyTiming = storage.getBoolean(KEY_LOW_LATENCY, fallback.lowLatencyTiming)
        )
    }

    fun saveGfxPreset(context: Context, preset: GfxPreset) {
        prefs(context).edit().putString(KEY_GFX_PRESET, preset.storage).apply()
    }

    fun saveCustomConfig(context: Context, config: Config) {
        prefs(context).edit()
            .putString(KEY_GFX_PRESET, GfxPreset.CUSTOM.storage)
            .putInt(KEY_INTERNAL_RESOLUTION, config.resolutionMode.coerceIn(0, 2))
            .putString(KEY_TEXTURE_FILTERING, config.textureFiltering.coreValue)
            .putInt(KEY_ANISOTROPIC, config.anisotropic)
            .putBoolean(KEY_SMART_2D, config.smart2dFiltering)
            .putString(KEY_LOWER_EFFECTS, config.lowerEffects.coreValue)
            .putBoolean(KEY_SKIP_BUFFER, config.skipBufferEffects)
            .putBoolean(KEY_SKIP_READBACKS, config.skipGpuReadbacks)
            .putBoolean(KEY_FAST_MEMORY, config.fastMemory)
            .putString(KEY_IO_TIMING, config.ioTiming.coreValue)
            .putBoolean(KEY_CACHE_ISO, config.cacheIsoInRam)
            .putInt(KEY_INFLIGHT, config.inflightFrames.coerceIn(0, 2))
            .putBoolean(KEY_FRAME_DUPLICATION, config.frameDuplication)
            .putBoolean(KEY_LOW_LATENCY, config.lowLatencyTiming)
            .apply()
    }

    /** Discreet in-game performance meter (real presented FPS). */
    fun perfMeter(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PERF_METER, false)

    fun savePerfMeter(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PERF_METER, enabled).apply()
    }

    /** 0 = smart/automatic, 1 = native 480×272, 2 = 2× 960×544. */
    fun internalResolution(context: Context): Int =
        prefs(context).getInt(KEY_INTERNAL_RESOLUTION, 0).coerceIn(0, 2)

    fun saveInternalResolution(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_INTERNAL_RESOLUTION, value.coerceIn(0, 2)).apply()
    }

    fun controlOpacity(context: Context): Int =
        prefs(context).getInt(KEY_CONTROL_OPACITY, 72).coerceIn(20, 100)

    fun saveControlOpacity(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_CONTROL_OPACITY, value.coerceIn(20, 100)).apply()
    }

    fun controlSize(context: Context): Int =
        prefs(context).getInt(KEY_CONTROL_SIZE, 100).coerceIn(70, 140)

    fun saveControlSize(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_CONTROL_SIZE, value.coerceIn(70, 140)).apply()
    }

    fun smartOpacity(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SMART_OPACITY, true)

    fun saveSmartOpacity(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SMART_OPACITY, enabled).apply()
    }

    /**
     * Per-control layout, encoded as
     * "key:nx,ny,scale,opacity,visible;..." where nx/ny are normalized
     * center coordinates, scale multiplies the control's base radius,
     * opacity is 20..100 or -1 to inherit the global opacity, and visible
     * is 1/0. Empty means the built-in ergonomic default layout. The older
     * global size/opacity/smart preferences keep working as defaults, so
     * existing users lose nothing when this layout is absent.
     */
    fun controlLayout(context: Context): String =
        prefs(context).getString(KEY_CONTROL_LAYOUT, "").orEmpty()

    fun saveControlLayout(context: Context, encoded: String) {
        prefs(context).edit().putString(KEY_CONTROL_LAYOUT, encoded).apply()
    }

    fun clearControlLayout(context: Context) {
        prefs(context).edit().remove(KEY_CONTROL_LAYOUT).apply()
    }

    /** Analog deadzone in percent (0..40). */
    fun analogDeadzone(context: Context): Int =
        prefs(context).getInt(KEY_ANALOG_DEADZONE, 10).coerceIn(0, 40)

    fun saveAnalogDeadzone(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_ANALOG_DEADZONE, value.coerceIn(0, 40)).apply()
    }

    /** Analog sensitivity in percent (50..200). */
    fun analogSensitivity(context: Context): Int =
        prefs(context).getInt(KEY_ANALOG_SENSITIVITY, 100).coerceIn(50, 200)

    fun saveAnalogSensitivity(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_ANALOG_SENSITIVITY, value.coerceIn(50, 200)).apply()
    }

    /** Touch vibration intensity in percent; 0 disables vibration. */
    fun vibrationIntensity(context: Context): Int =
        prefs(context).getInt(KEY_VIBRATION, 40).coerceIn(0, 100)

    fun saveVibrationIntensity(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_VIBRATION, value.coerceIn(0, 100)).apply()
    }

    fun controlPreset(context: Context): String =
        prefs(context).getString(KEY_PRESET, "padrao").orEmpty().ifBlank { "padrao" }

    fun saveControlPreset(context: Context, preset: String) {
        prefs(context).edit().putString(KEY_PRESET, preset).apply()
    }

    /**
     * Floating analog stick (default off / fixed): when disabled, the stick
     * stays fixed at the saved layout position for consistent thumb muscle
     * memory. When enabled, it spawns where the thumb lands in the left zone.
     */
    fun analogFloating(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ANALOG_FLOATING, false)

    fun saveAnalogFloating(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ANALOG_FLOATING, enabled).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
