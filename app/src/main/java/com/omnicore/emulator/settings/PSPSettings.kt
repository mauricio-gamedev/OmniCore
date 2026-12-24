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
     * Floating analog stick (Phase 2.1, default on): the stick spawns where
     * the thumb lands in the left zone and follows it. Off = fixed stick at
     * the saved layout position.
     */
    fun analogFloating(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ANALOG_FLOATING, true)

    fun saveAnalogFloating(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ANALOG_FLOATING, enabled).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
