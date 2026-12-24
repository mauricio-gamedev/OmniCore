package com.omnicore.emulator.emulation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.View
import com.omnicore.emulator.core.psp.PSPNativeBridge
import com.omnicore.emulator.settings.PSPSettings
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Clean, fully customizable PSP touch controls.
 *
 * Every control (buttons + analog stick) can be dragged to a new position,
 * resized, given its own opacity and hidden, from the in-game edit mode.
 * The layout persists in PSP-only preferences and is reapplied on launch;
 * the older global size/opacity/smart-opacity preferences remain the
 * defaults for controls without individual overrides.
 *
 * Touch targets are deliberately larger than the drawn circles and the
 * nearest control wins, so thumbs do not need pixel precision. Multitouch
 * is tracked per pointer: releasing one finger never drops another input,
 * and a finger can slide between face buttons.
 *
 * Button ids match the upstream PPSSPP libretro mapping.
 */
class PSPGamepadOverlayView(context: Context) : View(context) {

    private class Control(
        val key: String,
        val id: Int, // retro pad id, or ANALOG_ID for the stick
        val label: String,
        val defaultNx: Float,
        val defaultNy: Float,
        val factor: Float,
        val accent: Int
    ) {
        var nx: Float = defaultNx
        var ny: Float = defaultNy
        var scale: Float = 1f
        var opacity: Int = -1 // -1 inherits the global opacity
        var visible: Boolean = true
        var x: Float = 0f
        var y: Float = 0f
        var radius: Float = 1f
        val isAnalog: Boolean get() = id == ANALOG_ID
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1.3f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val analogFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val analogRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1.5f
    }
    private val analogKnobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val editorTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = resources.displayMetrics.scaledDensity * 14f
        isFakeBoldText = true
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
    }
    private val editorHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 220, 232, 255)
        textSize = resources.displayMetrics.scaledDensity * 12f
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
    }

    // Ergonomic default: D-pad upper-left thumb arc, analog lower-left,
    // face buttons in a right thumb diamond, L/R at the top corners,
    // Select/Start small at the bottom center.
    private val controls = arrayOf(
        Control("dpad_up", 4, "↑", 0.120f, 0.440f, 0.052f, COLOR_BLUE),
        Control("dpad_down", 5, "↓", 0.120f, 0.620f, 0.052f, COLOR_BLUE),
        Control("dpad_left", 6, "←", 0.052f, 0.530f, 0.052f, COLOR_BLUE),
        Control("dpad_right", 7, "→", 0.188f, 0.530f, 0.052f, COLOR_BLUE),
        Control("analog", ANALOG_ID, "ANALÓGICO", 0.170f, 0.820f, 0.115f, COLOR_BLUE),
        Control("l", 10, "L", 0.085f, 0.115f, 0.046f, COLOR_BLUE),
        Control("r", 11, "R", 0.915f, 0.115f, 0.046f, COLOR_BLUE),
        Control("triangle", 9, "△", 0.870f, 0.400f, 0.055f, COLOR_GREEN),
        Control("square", 1, "□", 0.795f, 0.530f, 0.055f, COLOR_PURPLE),
        Control("circle", 8, "○", 0.945f, 0.530f, 0.055f, COLOR_RED),
        Control("cross", 0, "✕", 0.870f, 0.660f, 0.055f, COLOR_BLUE),
        Control("select", 2, "SELECT", 0.430f, 0.920f, 0.034f, COLOR_MUTED),
        Control("start", 3, "START", 0.570f, 0.920f, 0.034f, COLOR_MUTED)
    )
    private val analogControl: Control get() = controls.first { it.isAnalog }

    private val pointerButtons = SparseIntArray()
    private val pressedIds = HashSet<Int>()
    private var activeUntilMs = 0L
    private var analogX = 0f
    private var analogY = 0f
    private var analogPointerId = INVALID_POINTER

    private var controlOpacity = PSPSettings.controlOpacity(context)
    private var controlSize = PSPSettings.controlSize(context) / 100f
    private var smartOpacity = PSPSettings.smartOpacity(context)
    private var analogDeadzone = PSPSettings.analogDeadzone(context) / 100f
    private var analogSensitivity = PSPSettings.analogSensitivity(context) / 100f
    private var vibrationIntensity = PSPSettings.vibrationIntensity(context)
    private val smartDimRunnable = Runnable { invalidate() }

    private var editMode = false
    private var selectedKey: String? = null
    private var editSnapshot: String? = null
    private var dragPointerId = INVALID_POINTER
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setBackgroundColor(Color.TRANSPARENT)
        decodeLayout(PSPSettings.controlLayout(context))
    }

    // ---- layout persistence -------------------------------------------------

    private fun encodeLayout(): String = controls.joinToString(";") { control ->
        "${control.key}:${control.nx},${control.ny},${control.scale}," +
            "${control.opacity},${if (control.visible) 1 else 0}"
    }

    private fun decodeLayout(encoded: String) {
        if (encoded.isBlank()) return
        val byKey = controls.associateBy { it.key }
        encoded.split(';').forEach { entry ->
            val parts = entry.split(':')
            if (parts.size != 2) return@forEach
            val control = byKey[parts[0]] ?: return@forEach
            val values = parts[1].split(',')
            if (values.size != 5) return@forEach
            control.nx = values[0].toFloatOrNull()?.coerceIn(0.02f, 0.98f) ?: control.nx
            control.ny = values[1].toFloatOrNull()?.coerceIn(0.03f, 0.97f) ?: control.ny
            control.scale = values[2].toFloatOrNull()?.coerceIn(0.5f, 2f) ?: control.scale
            control.opacity = values[3].toIntOrNull()?.let {
                if (it < 0) -1 else it.coerceIn(20, 100)
            } ?: control.opacity
            control.visible = values[4] != "0"
        }
    }

    private fun persistLayout() {
        PSPSettings.saveControlLayout(context, encodeLayout())
    }

    private fun applyPresetPositions(preset: String) {
        controls.forEach { control ->
            control.nx = control.defaultNx
            control.ny = control.defaultNy
            control.opacity = -1
            control.visible = true
            control.scale = when (preset) {
                "compacto" -> 0.8f
                "grande" -> 1.3f
                else -> 1f
            }
        }
        if (preset == "compacto") {
            // Pull the clusters toward the corners to free the center.
            controls.forEach { control ->
                control.nx = if (control.nx < 0.5f) control.nx * 0.9f
                    else 1f - (1f - control.nx) * 0.9f
            }
        }
        layoutControls()
        persistLayout()
        PSPSettings.saveControlPreset(context, preset)
        invalidate()
    }

    // ---- public API used by the activity ------------------------------------

    fun applyControlSettings(opacity: Int, sizePercent: Int, intelligentOpacity: Boolean) {
        controlOpacity = opacity.coerceIn(20, 100)
        controlSize = sizePercent.coerceIn(70, 140) / 100f
        smartOpacity = intelligentOpacity
        analogDeadzone = PSPSettings.analogDeadzone(context) / 100f
        analogSensitivity = PSPSettings.analogSensitivity(context) / 100f
        vibrationIntensity = PSPSettings.vibrationIntensity(context)
        layoutControls()
        invalidate()
    }

    fun isEditMode(): Boolean = editMode

    fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        editMode = enabled
        releaseAll()
        if (enabled) {
            editSnapshot = encodeLayout()
        } else {
            editSnapshot = null
            selectedKey = null
            dragPointerId = INVALID_POINTER
        }
        invalidate()
    }

    /** Leaves edit mode keeping the changes (already persisted while editing). */
    fun finishEditMode() = setEditMode(false)

    /** Leaves edit mode restoring the layout from before editing started. */
    fun cancelEditMode() {
        val snapshot = editSnapshot
        if (snapshot != null) {
            decodeLayout(snapshot)
            persistLayout()
            layoutControls()
        }
        setEditMode(false)
    }

    fun selectedControlLabel(): String? =
        controls.firstOrNull { it.key == selectedKey }?.let { control ->
            when {
                control.isAnalog -> "Analógico"
                control.label.length == 1 -> "Botão ${control.label}"
                else -> control.label.lowercase().replaceFirstChar { it.uppercase() }
            }
        }

    fun adjustSelectedScale(delta: Float): Boolean {
        val control = controls.firstOrNull { it.key == selectedKey } ?: return false
        control.scale = (control.scale + delta).coerceIn(0.5f, 2f)
        layoutControls()
        persistLayout()
        invalidate()
        return true
    }

    fun adjustSelectedOpacity(delta: Int): Boolean {
        val control = controls.firstOrNull { it.key == selectedKey } ?: return false
        val current = if (control.opacity < 0) controlOpacity else control.opacity
        control.opacity = (current + delta).coerceIn(20, 100)
        persistLayout()
        invalidate()
        return true
    }

    fun toggleSelectedVisible(): Boolean {
        val control = controls.firstOrNull { it.key == selectedKey } ?: return false
        control.visible = !control.visible
        persistLayout()
        invalidate()
        return true
    }

    fun applyPreset(preset: String) = applyPresetPositions(preset)

    fun resetLayout() {
        PSPSettings.clearControlLayout(context)
        applyPresetPositions("padrao")
        selectedKey = null
    }

    // ---- geometry -------------------------------------------------------------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutControls()
    }

    private fun layoutControls() {
        if (width <= 0 || height <= 0) return
        val short = min(width, height).toFloat().coerceAtLeast(1f)
        controls.forEach { control ->
            control.x = width * control.nx
            control.y = height * control.ny
            control.radius = short * control.factor * controlSize * control.scale
        }
    }

    // ---- drawing --------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val active = SystemClock.uptimeMillis() <= activeUntilMs ||
            analogPointerId != INVALID_POINTER || pointerButtons.size() > 0
        controls.forEach { control ->
            if (!control.visible && !editMode) return@forEach
            val alpha = alphaFor(control, active)
            if (control.isAnalog) drawAnalog(canvas, control, alpha)
            else drawButton(canvas, control, alpha)
            if (editMode && control.key == selectedKey) {
                strokePaint.color = Color.argb(255, 255, 214, 90)
                canvas.drawCircle(control.x, control.y, control.radius * 1.18f, strokePaint)
            }
        }
        if (editMode) drawEditorBanner(canvas)
    }

    private fun alphaFor(control: Control, active: Boolean): Int {
        if (editMode) return if (control.visible) 235 else 90
        val base = if (control.opacity < 0) controlOpacity else control.opacity
        val configured = (base * 2.55f).toInt().coerceIn(20, 255)
        return if (smartOpacity && !active) (configured * 0.55f).toInt() else configured
    }

    private fun drawEditorBanner(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val selected = selectedControlLabel() ?: "toque em um controle para selecionar"
        canvas.drawText("Editando controles — $selected", 20f * density, 34f * density, editorTextPaint)
        canvas.drawText(
            "Arraste para mover • use o menu ⋮ para tamanho, opacidade, ocultar e concluir",
            20f * density, 56f * density, editorHintPaint
        )
    }

    private fun drawAnalog(canvas: Canvas, control: Control, alpha: Int) {
        analogFillPaint.color = Color.argb(42 * alpha / 255, 134, 201, 255)
        analogRingPaint.color = Color.argb(185 * alpha / 255, 201, 226, 255)
        canvas.drawCircle(control.x, control.y, control.radius, analogFillPaint)
        canvas.drawCircle(control.x, control.y, control.radius, analogRingPaint)
        val knobX = control.x + analogX * control.radius * 0.68f
        val knobY = control.y + analogY * control.radius * 0.68f
        analogKnobPaint.color = Color.argb(175 * alpha / 255, 229, 239, 255)
        canvas.drawCircle(knobX, knobY, control.radius * 0.36f, analogKnobPaint)
    }

    private fun drawButton(canvas: Canvas, control: Control, alpha: Int) {
        val isPressed = control.id in pressedIds
        val radius = control.radius * if (isPressed) 1.06f else 1f
        fillPaint.color = if (isPressed) {
            Color.argb(215, Color.red(control.accent), Color.green(control.accent), Color.blue(control.accent))
        } else {
            Color.argb(alpha * 3 / 5, 18, 24, 40)
        }
        canvas.drawCircle(control.x, control.y, radius, fillPaint)
        strokePaint.color = Color.argb(
            if (isPressed) 245 else alpha,
            Color.red(control.accent), Color.green(control.accent), Color.blue(control.accent)
        )
        canvas.drawCircle(control.x, control.y, radius, strokePaint)
        textPaint.alpha = if (isPressed) 255 else alpha
        textPaint.textSize = (if (control.label.length == 1) radius * 0.82f else radius * 0.46f)
            .coerceAtLeast(resources.displayMetrics.scaledDensity * 8f)
        val baseline = control.y - (textPaint.ascent() + textPaint.descent()) / 2f
        canvas.drawText(control.label, control.x, baseline, textPaint)
    }

    // ---- touch ------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editMode) return onEditorTouch(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)
                val analog = analogControl
                if (analog.visible && analogPointerId == INVALID_POINTER &&
                    within(x, y, analog.x, analog.y, analog.radius * 1.5f)
                ) {
                    analogPointerId = pointerId
                    updateAnalog(x, y)
                } else {
                    nearestButton(x, y)?.let { press(pointerId, it.id) }
                }
                markActive(1400L)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (analogPointerId != INVALID_POINTER) {
                    val index = event.findPointerIndex(analogPointerId)
                    if (index >= 0) updateAnalog(event.getX(index), event.getY(index))
                }
                // Let a finger slide between buttons without lifting.
                for (index in 0 until event.pointerCount) {
                    val pointerId = event.getPointerId(index)
                    if (pointerId == analogPointerId) continue
                    val currentIndex = pointerButtons.indexOfKey(pointerId)
                    if (currentIndex < 0) continue
                    val currentId = pointerButtons.valueAt(currentIndex)
                    val target = nearestButton(event.getX(index), event.getY(index))
                    if (target != null && target.id != currentId) {
                        release(pointerId)
                        press(pointerId, target.id)
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val pointerId = event.getPointerId(event.actionIndex)
                if (pointerId == analogPointerId) {
                    analogPointerId = INVALID_POINTER
                    analogX = 0f
                    analogY = 0f
                    PSPNativeBridge.setAnalog(0f, 0f)
                }
                release(pointerId)
                markActive(900L)
                invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                releaseAll()
                invalidate()
                return true
            }
        }
        return true
    }

    private fun onEditorTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val x = event.getX(index)
                val y = event.getY(index)
                val target = nearestControl(x, y, includeHidden = true)
                if (target != null) {
                    selectedKey = target.key
                    dragPointerId = event.getPointerId(index)
                    dragOffsetX = target.x - x
                    dragOffsetY = target.y - y
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragPointerId != INVALID_POINTER) {
                    val index = event.findPointerIndex(dragPointerId)
                    val control = controls.firstOrNull { it.key == selectedKey }
                    if (index >= 0 && control != null && width > 0 && height > 0) {
                        control.nx = ((event.getX(index) + dragOffsetX) / width)
                            .coerceIn(0.02f, 0.98f)
                        control.ny = ((event.getY(index) + dragOffsetY) / height)
                            .coerceIn(0.03f, 0.97f)
                        layoutControls()
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                if (event.getPointerId(event.actionIndex) == dragPointerId) {
                    dragPointerId = INVALID_POINTER
                    persistLayout()
                }
                invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragPointerId = INVALID_POINTER
                invalidate()
                return true
            }
        }
        return true
    }

    /** Nearest visible button whose enlarged touch target contains the point. */
    private fun nearestButton(x: Float, y: Float): Control? =
        controls.filter { !it.isAnalog && it.visible }
            .map { it to distanceRatio(x, y, it) }
            .filter { it.second <= TOUCH_TARGET_FACTOR }
            .minByOrNull { it.second }?.first

    private fun nearestControl(x: Float, y: Float, includeHidden: Boolean): Control? =
        controls.filter { includeHidden || it.visible }
            .map { it to distanceRatio(x, y, it) }
            .filter { it.second <= TOUCH_TARGET_FACTOR }
            .minByOrNull { it.second }?.first

    private fun distanceRatio(x: Float, y: Float, control: Control): Float {
        val dx = x - control.x
        val dy = y - control.y
        return sqrt(dx * dx + dy * dy) / control.radius.coerceAtLeast(1f)
    }

    private fun within(x: Float, y: Float, centerX: Float, centerY: Float, radius: Float): Boolean {
        val dx = x - centerX
        val dy = y - centerY
        return dx * dx + dy * dy <= radius * radius
    }

    private fun markActive(delayMs: Long) {
        activeUntilMs = SystemClock.uptimeMillis() + delayMs
        removeCallbacks(smartDimRunnable)
        if (smartOpacity) postDelayed(smartDimRunnable, delayMs + 20L)
    }

    private fun updateAnalog(x: Float, y: Float) {
        val analog = analogControl
        var dx = (x - analog.x) / analog.radius.coerceAtLeast(1f)
        var dy = (y - analog.y) / analog.radius.coerceAtLeast(1f)
        val magnitude = sqrt(dx * dx + dy * dy)
        if (magnitude <= analogDeadzone) {
            dx = 0f
            dy = 0f
        } else {
            // Rescale past the deadzone so the full range stays reachable,
            // then apply the user's sensitivity.
            val scaled = ((magnitude - analogDeadzone) / (1f - analogDeadzone))
                .coerceIn(0f, 1f) * analogSensitivity
            val clamped = scaled.coerceAtMost(1f)
            dx = dx / magnitude * clamped
            dy = dy / magnitude * clamped
        }
        analogX = dx
        analogY = dy
        PSPNativeBridge.setAnalog(dx, dy)
    }

    private fun press(pointerId: Int, buttonId: Int) {
        val alreadyHeld = (0 until pointerButtons.size()).any { pointerButtons.valueAt(it) == buttonId }
        pointerButtons.put(pointerId, buttonId)
        if (!alreadyHeld) {
            pressedIds += buttonId
            PSPNativeBridge.setButton(buttonId, true)
            vibrate()
        }
    }

    private fun release(pointerId: Int) {
        val index = pointerButtons.indexOfKey(pointerId)
        if (index < 0) return
        val buttonId = pointerButtons.valueAt(index)
        pointerButtons.removeAt(index)
        val stillHeld = (0 until pointerButtons.size()).any { pointerButtons.valueAt(it) == buttonId }
        if (!stillHeld) {
            pressedIds -= buttonId
            PSPNativeBridge.setButton(buttonId, false)
        }
    }

    fun releaseAll() {
        val ids = (0 until pointerButtons.size()).map { pointerButtons.valueAt(it) }.toSet()
        ids.forEach { PSPNativeBridge.setButton(it, false) }
        pointerButtons.clear()
        pressedIds.clear()
        analogPointerId = INVALID_POINTER
        analogX = 0f
        analogY = 0f
        PSPNativeBridge.setAnalog(0f, 0f)
        invalidate()
    }

    private fun vibrate() {
        if (vibrationIntensity <= 0) return
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (!vibrator.hasVibrator()) return
        val amplitude = (vibrationIntensity * 2.55f).toInt().coerceIn(1, 255)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(18L, amplitude))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(18L)
            }
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(smartDimRunnable)
        releaseAll()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val INVALID_POINTER = -1
        const val ANALOG_ID = -2
        const val TOUCH_TARGET_FACTOR = 1.65f
        const val COLOR_BLUE = 0xFF84C8FF.toInt()
        const val COLOR_GREEN = 0xFF5FD29F.toInt()
        const val COLOR_PURPLE = 0xFFB495FF.toInt()
        const val COLOR_RED = 0xFFFF7084.toInt()
        const val COLOR_MUTED = 0xFF9BA6BE.toInt()
    }
}
