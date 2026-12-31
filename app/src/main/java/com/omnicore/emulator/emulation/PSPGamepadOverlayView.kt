package com.omnicore.emulator.emulation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.View
import com.omnicore.emulator.core.psp.PSPNativeBridge
import com.omnicore.emulator.settings.PSPSettings
import kotlin.math.abs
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
 * Alpha 16 ergonomic redesign: sizes are in dp, controls sit inside the
 * natural thumb arcs away from system-gesture edges with a minimalist
 * translucent dark finish and high-contrast outlines, shoulders use wide
 * rounded rectangles, and the analog stick defaults to FIXED (with visible
 * center, deadzone guide, diagonal cap <= 1.0, and continuous tracking).
 * Optional floating mode remains gated by the existing preference key.
 * Multitouch is tracked per pointer with hysteresis when sliding between
 * buttons, and the touch path performs no allocations.
 *
 * Button ids match the upstream PPSSPP libretro mapping.
 */
class PSPGamepadOverlayView(
    context: Context,
    private val previewMode: Boolean = false
) : View(context) {

    var onSelectionChanged: ((String?) -> Unit)? = null

    private class Control(
        val key: String,
        val id: Int, // retro pad id, or ANALOG_ID for the stick
        val label: String,
        val defaultNx: Float,
        val defaultNy: Float,
        val baseRadiusDp: Float,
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
    private val edgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2.4f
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
    private val analogGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1f
    }
    private val analogKnobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scratchRect = RectF()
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

    // Ergonomic default (positions tuned for a ~800x400dp landscape phone):
    // D-pad upper-left, analog anchor lower-left, face diamond centered in
    // the right thumb arc (adjacent centers ~88dp apart, so enlarged touch
    // targets do not overlap), wide rounded-rect L/R pulled in from the top
    // corners, and compact Select/Start pills at the bottom center.
    // Radii are dp: face buttons 60dp, D-pad 52dp, L/R 56dp, analog 104dp.
    private val controls = arrayOf(
        Control("dpad_up", 4, "↑", 0.118f, 0.245f, 26f, COLOR_NEUTRAL),
        Control("dpad_down", 5, "↓", 0.118f, 0.505f, 26f, COLOR_NEUTRAL),
        Control("dpad_left", 6, "←", 0.055f, 0.375f, 26f, COLOR_NEUTRAL),
        Control("dpad_right", 7, "→", 0.181f, 0.375f, 26f, COLOR_NEUTRAL),
        Control("analog", ANALOG_ID, "ANALÓGICO", 0.145f, 0.785f, 52f, COLOR_NEUTRAL),
        Control("l", 10, "L", 0.115f, 0.105f, 28f, COLOR_NEUTRAL),
        Control("r", 11, "R", 0.885f, 0.105f, 28f, COLOR_NEUTRAL),
        Control("triangle", 9, "△", 0.848f, 0.535f, 30f, COLOR_GREEN),
        Control("square", 1, "□", 0.770f, 0.690f, 30f, COLOR_PURPLE),
        Control("circle", 8, "○", 0.926f, 0.690f, 30f, COLOR_RED),
        Control("cross", 0, "✕", 0.848f, 0.845f, 30f, COLOR_BLUE),
        Control("select", 2, "SELECT", 0.425f, 0.915f, 22f, COLOR_MUTED),
        Control("start", 3, "START", 0.575f, 0.915f, 22f, COLOR_MUTED)
    )
    private val analogControl: Control get() = controls.first { it.isAnalog }

    private val pointerButtons = SparseIntArray()
    private val pressedIds = HashSet<Int>()
    private var activeUntilMs = 0L
    private var analogX = 0f
    private var analogY = 0f
    private var analogPointerId = INVALID_POINTER
    // Alpha 16: enforce fixed analog stick even if legacy prefs contain true.
    private val analogFloating = false
    // Dynamic center of the floating stick while a thumb holds it.
    private var analogCenterX = 0f
    private var analogCenterY = 0f

    private var controlOpacity = PSPSettings.controlOpacity(context)
    private var controlSize = PSPSettings.controlSize(context) / 100f
    private var smartOpacity = PSPSettings.smartOpacity(context)
    private var analogDeadzone = PSPSettings.analogDeadzone(context) / 100f
    private var analogSensitivity = PSPSettings.analogSensitivity(context) / 100f
    private var vibrationIntensity = PSPSettings.vibrationIntensity(context)
    private val smartDimRunnable = Runnable { invalidate() }

    @Volatile private var editMode = false
    @Volatile var gameplayInputEnabled = true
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
            control.nx = values[0].toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.02f, 0.98f) ?: control.nx
            control.ny = values[1].toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.03f, 0.97f) ?: control.ny
            control.scale = values[2].toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: control.scale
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
                "compacto" -> 0.85f
                "grande" -> 1.18f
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
        val density = resources.displayMetrics.density
        // dp sizes, gently shrunk on short screens so clusters still fit.
        val shortDp = min(width, height) / density
        val uiScale = (shortDp / 400f).coerceIn(0.78f, 1.1f)
        controls.forEach { control ->
            control.x = width * control.nx
            control.y = height * control.ny
            control.radius = control.baseRadiusDp * density * uiScale *
                controlSize * control.scale
        }
        if (analogPointerId == INVALID_POINTER) {
            analogCenterX = analogControl.x
            analogCenterY = analogControl.y
        }
        updateGestureExclusion()
    }

    /** Keep Android edge gestures from stealing touches on the controls. */
    private fun updateGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val rects = ArrayList<Rect>(controls.size + 1)
        controls.forEach { control ->
            if (!control.visible) return@forEach
            val hw = (halfWidthFor(control, control.radius) * TOUCH_TARGET_FACTOR).toInt()
            val hh = (halfHeightFor(control, control.radius) * TOUCH_TARGET_FACTOR).toInt()
            rects += Rect(
                (control.x - hw).toInt().coerceAtLeast(0),
                (control.y - hh).toInt().coerceAtLeast(0),
                (control.x + hw).toInt().coerceAtMost(width),
                (control.y + hh).toInt().coerceAtMost(height)
            )
        }
        // Reserve the floating-analog spawn zone only when explicitly enabled.
        if (analogFloating) {
            rects += Rect(0, (height * ANALOG_ZONE_TOP).toInt(),
                (width * ANALOG_ZONE_RIGHT).toInt(), height)
        }
        systemGestureExclusionRects = rects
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
                val pad = resources.displayMetrics.density * 4f
                if (isShoulder(control) || isPill(control)) {
                    val hw = halfWidthFor(control, control.radius) + pad
                    val hh = halfHeightFor(control, control.radius) + pad
                    val corner = if (isShoulder(control)) control.radius * 0.34f else hh
                    scratchRect.set(control.x - hw, control.y - hh, control.x + hw, control.y + hh)
                    canvas.drawRoundRect(scratchRect, corner, corner, strokePaint)
                } else {
                    canvas.drawCircle(control.x, control.y, control.radius + pad, strokePaint)
                }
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
            if (previewMode) "Arraste para mover • use a barra do editor para tamanho, opacidade e ocultar"
            else "Arraste para mover • use o menu ⋮ para tamanho, opacidade, ocultar e concluir",
            20f * density, 56f * density, editorHintPaint
        )
    }

    private fun drawAnalog(canvas: Canvas, control: Control, alpha: Int) {
        val held = analogPointerId != INVALID_POINTER
        // Floating stick: faint ghost at the anchor while idle, full stick
        // under the thumb while held. Fixed stick: always at the anchor.
        val centerX = if (held) analogCenterX else control.x
        val centerY = if (held) analogCenterY else control.y
        val effectiveAlpha = if (analogFloating && !held && !editMode) alpha * 45 / 100 else alpha
        val travel = control.radius * ANALOG_TRAVEL_FACTOR
        analogFillPaint.color = Color.argb(92 * effectiveAlpha / 255, 12, 16, 26)
        edgeStrokePaint.color = Color.argb(110 * effectiveAlpha / 255, 0, 0, 0)
        analogRingPaint.color = Color.argb(
            if (held) 235 else 175 * effectiveAlpha / 255,
            232, 238, 248
        )
        canvas.drawCircle(centerX, centerY, control.radius, analogFillPaint)
        canvas.drawCircle(centerX, centerY, control.radius, edgeStrokePaint)
        canvas.drawCircle(centerX, centerY, control.radius, analogRingPaint)
        // Inner deadzone and travel guide rings for clear fixed-stick reference.
        analogGuidePaint.color = Color.argb(72 * effectiveAlpha / 255, 220, 230, 245)
        canvas.drawCircle(centerX, centerY, travel * 0.62f, analogGuidePaint)
        if (analogDeadzone > 0.01f) {
            analogGuidePaint.color = Color.argb(96 * effectiveAlpha / 255, 220, 230, 245)
            canvas.drawCircle(centerX, centerY, travel * analogDeadzone.coerceIn(0.06f, 0.5f), analogGuidePaint)
        }
        analogKnobPaint.color = Color.argb(140 * effectiveAlpha / 255, 235, 242, 252)
        canvas.drawCircle(centerX, centerY, resources.displayMetrics.density * 2.2f, analogKnobPaint)
        val knobX = centerX + analogX * travel
        val knobY = centerY + analogY * travel
        val knobR = control.radius * 0.36f
        analogKnobPaint.color = Color.argb(
            (if (held) 220 else 170) * effectiveAlpha / 255,
            if (held) 255 else 222,
            if (held) 255 else 232,
            if (held) 255 else 248
        )
        canvas.drawCircle(knobX, knobY, knobR, edgeStrokePaint)
        canvas.drawCircle(knobX, knobY, knobR, analogKnobPaint)
        analogRingPaint.color = Color.argb(if (held) 250 else 185 * effectiveAlpha / 255, 255, 255, 255)
        canvas.drawCircle(knobX, knobY, knobR, analogRingPaint)
        if (editMode) {
            textPaint.alpha = 235
            textPaint.textSize = control.radius * 0.26f
            val baseline = control.y - (textPaint.ascent() + textPaint.descent()) / 2f
            canvas.drawText(control.label, control.x, baseline, textPaint)
        }
    }

    private fun drawButton(canvas: Canvas, control: Control, alpha: Int) {
        val isPressed = control.id in pressedIds
        val radius = control.radius * if (isPressed) 1.06f else 1f
        val accentR = Color.red(control.accent)
        val accentG = Color.green(control.accent)
        val accentB = Color.blue(control.accent)
        fillPaint.color = if (isPressed) {
            Color.argb(196, accentR, accentG, accentB)
        } else {
            Color.argb(alpha * 11 / 25, 14, 18, 28)
        }
        edgeStrokePaint.color = Color.argb(alpha * 95 / 255, 0, 0, 0)
        strokePaint.color = if (isPressed) {
            Color.argb(250, 255, 255, 255)
        } else {
            Color.argb(
                (alpha * 205 / 255).coerceIn(28, 235),
                (accentR * 6 + 240 * 4) / 10,
                (accentG * 6 + 244 * 4) / 10,
                (accentB * 6 + 250 * 4) / 10
            )
        }
        // Wide rounded-rect shoulders and compact pills for clear ergonomics.
        if (isShoulder(control) || isPill(control)) {
            val halfW = halfWidthFor(control, radius)
            val halfH = halfHeightFor(control, radius)
            val corner = if (isShoulder(control)) radius * 0.30f else halfH
            scratchRect.set(control.x - halfW, control.y - halfH, control.x + halfW, control.y + halfH)
            canvas.drawRoundRect(scratchRect, corner, corner, fillPaint)
            canvas.drawRoundRect(scratchRect, corner, corner, edgeStrokePaint)
            canvas.drawRoundRect(scratchRect, corner, corner, strokePaint)
        } else {
            canvas.drawCircle(control.x, control.y, radius, fillPaint)
            canvas.drawCircle(control.x, control.y, radius, edgeStrokePaint)
            canvas.drawCircle(control.x, control.y, radius, strokePaint)
        }
        textPaint.alpha = if (isPressed) 255 else alpha
        textPaint.textSize = when {
            control.label.length == 1 -> radius * 0.80f
            isPill(control) -> radius * 0.42f
            else -> radius * 0.50f
        }.coerceAtLeast(resources.displayMetrics.scaledDensity * 8f)
        val baseline = control.y - (textPaint.ascent() + textPaint.descent()) / 2f
        canvas.drawText(control.label, control.x, baseline, textPaint)
    }

    // ---- touch ------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editMode) return onEditorTouch(event)
        if (!gameplayInputEnabled) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)
                parent?.requestDisallowInterceptTouchEvent(true)
                val analog = analogControl
                val button = nearestButton(x, y)
                val inAnalogZone = x <= width * ANALOG_ZONE_RIGHT &&
                    y >= height * ANALOG_ZONE_TOP
                when {
                    // Floating stick spawns under the thumb anywhere in the
                    // left zone, unless the touch clearly lands on a button.
                    analog.visible && analogFloating &&
                        analogPointerId == INVALID_POINTER && inAnalogZone &&
                        (button == null || distanceRatio(x, y, button) > 1.15f) -> {
                        analogPointerId = pointerId
                        analogCenterX = x.coerceIn(analog.radius * 0.6f, width - analog.radius * 0.6f)
                        analogCenterY = y.coerceIn(analog.radius * 0.6f, height - analog.radius * 0.6f)
                        updateAnalog(x, y)
                    }
                    analog.visible && !analogFloating &&
                        analogPointerId == INVALID_POINTER &&
                        within(x, y, analog.x, analog.y, analog.radius * 1.45f) -> {
                        analogPointerId = pointerId
                        analogCenterX = analog.x
                        analogCenterY = analog.y
                        updateAnalog(x, y)
                    }
                    button != null -> press(pointerId, button.id)
                    // Track the finger anyway so sliding onto a button works.
                    else -> pointerButtons.put(pointerId, NO_BUTTON)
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
                // Slide between buttons without lifting, with hysteresis so
                // a thumb resting between two buttons does not flicker, and
                // release when the finger slides off every button.
                for (index in 0 until event.pointerCount) {
                    val pointerId = event.getPointerId(index)
                    if (pointerId == analogPointerId) continue
                    val currentIndex = pointerButtons.indexOfKey(pointerId)
                    if (currentIndex < 0) continue
                    val currentId = pointerButtons.valueAt(currentIndex)
                    val x = event.getX(index)
                    val y = event.getY(index)
                    val target = nearestButton(x, y)
                    when {
                        target == null -> {
                            if (currentId != NO_BUTTON) {
                                releaseButton(pointerId, currentId)
                                pointerButtons.put(pointerId, NO_BUTTON)
                            }
                        }
                        target.id == currentId -> Unit
                        currentId == NO_BUTTON -> press(pointerId, target.id)
                        else -> {
                            val current = controls.firstOrNull { it.id == currentId }
                            val currentRatio = current?.let { distanceRatio(x, y, it) } ?: 99f
                            if (distanceRatio(x, y, target) < currentRatio - SLIDE_HYSTERESIS) {
                                releaseButton(pointerId, currentId)
                                press(pointerId, target.id)
                            }
                        }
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
                    analogCenterX = analogControl.x
                    analogCenterY = analogControl.y
                    if (!previewMode) PSPNativeBridge.setAnalog(0f, 0f)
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
                    onSelectionChanged?.invoke(selectedControlLabel())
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

    /** Nearest visible button whose enlarged touch target contains the
     *  point. Allocation-free: this runs on every touch move. */
    private fun nearestButton(x: Float, y: Float): Control? {
        var best: Control? = null
        var bestRatio = TOUCH_TARGET_FACTOR
        for (control in controls) {
            if (control.isAnalog || !control.visible) continue
            val ratio = distanceRatio(x, y, control)
            if (ratio <= bestRatio) {
                bestRatio = ratio
                best = control
            }
        }
        return best
    }

    private fun nearestControl(x: Float, y: Float, includeHidden: Boolean): Control? {
        var best: Control? = null
        var bestRatio = TOUCH_TARGET_FACTOR
        for (control in controls) {
            if (!includeHidden && !control.visible) continue
            val ratio = distanceRatio(x, y, control)
            if (ratio <= bestRatio) {
                bestRatio = ratio
                best = control
            }
        }
        return best
    }

    private fun distanceRatio(x: Float, y: Float, control: Control): Float {
        val dx = x - control.x
        val dy = y - control.y
        if (isShoulder(control) || isPill(control)) {
            val hw = halfWidthFor(control, control.radius).coerceAtLeast(1f)
            val hh = halfHeightFor(control, control.radius).coerceAtLeast(1f)
            return maxOf(abs(dx) / hw, abs(dy) / hh)
        }
        return sqrt(dx * dx + dy * dy) / control.radius.coerceAtLeast(1f)
    }

    private fun isShoulder(control: Control): Boolean =
        control.key == "l" || control.key == "r"

    private fun isPill(control: Control): Boolean =
        control.key == "select" || control.key == "start"

    private fun halfWidthFor(control: Control, radius: Float): Float = when {
        isShoulder(control) -> radius * SHOULDER_HALF_W
        isPill(control) -> radius * PILL_HALF_W
        else -> radius
    }

    private fun halfHeightFor(control: Control, radius: Float): Float = when {
        isShoulder(control) -> radius * SHOULDER_HALF_H
        isPill(control) -> radius * PILL_HALF_H
        else -> radius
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
        val travel = (analog.radius * ANALOG_TRAVEL_FACTOR).coerceAtLeast(1f)
        var dx = x - analogCenterX
        var dy = y - analogCenterY
        var distance = sqrt(dx * dx + dy * dy)
        if (analogFloating && distance > travel) {
            // Dynamic recentering: the base follows the thumb so deflection
            // stays at maximum instead of the input dropping out.
            val excess = (distance - travel) / distance
            analogCenterX = (analogCenterX + dx * excess)
                .coerceIn(analog.radius * 0.6f, width - analog.radius * 0.6f)
            analogCenterY = (analogCenterY + dy * excess)
                .coerceIn(analog.radius * 0.6f, height - analog.radius * 0.6f)
            dx = x - analogCenterX
            dy = y - analogCenterY
            distance = sqrt(dx * dx + dy * dy)
        }
        val magnitude = (distance / travel).coerceAtMost(1f)
        if (magnitude <= analogDeadzone || distance < 0.5f) {
            analogX = 0f
            analogY = 0f
        } else {
            // Rescale past the deadzone, then a gentle response curve:
            // fine control for small movements, full speed at the rim.
            val linear = (magnitude - analogDeadzone) / (1f - analogDeadzone)
            val curved = Math.pow(linear.toDouble(), ANALOG_CURVE).toFloat()
            val scaled = (curved * analogSensitivity).coerceAtMost(1f)
            analogX = dx / distance * scaled
            analogY = dy / distance * scaled
        }
        if (!previewMode) PSPNativeBridge.setAnalog(analogX, analogY)
    }

    private fun press(pointerId: Int, buttonId: Int) {
        val alreadyHeld = (0 until pointerButtons.size()).any { pointerButtons.valueAt(it) == buttonId }
        pointerButtons.put(pointerId, buttonId)
        if (!alreadyHeld) {
            pressedIds += buttonId
            if (!previewMode) PSPNativeBridge.setButton(buttonId, true)
            vibrate()
        }
    }

    private fun release(pointerId: Int) {
        val index = pointerButtons.indexOfKey(pointerId)
        if (index < 0) return
        val buttonId = pointerButtons.valueAt(index)
        pointerButtons.removeAt(index)
        if (buttonId != NO_BUTTON) {
            val stillHeld = (0 until pointerButtons.size())
                .any { pointerButtons.valueAt(it) == buttonId }
            if (!stillHeld) {
                pressedIds -= buttonId
                if (!previewMode) PSPNativeBridge.setButton(buttonId, false)
            }
        }
    }

    /** Releases a button but keeps tracking the finger for slide-in. */
    private fun releaseButton(pointerId: Int, buttonId: Int) {
        val stillHeld = (0 until pointerButtons.size()).any {
            pointerButtons.keyAt(it) != pointerId && pointerButtons.valueAt(it) == buttonId
        }
        if (!stillHeld) {
            pressedIds -= buttonId
            if (!previewMode) PSPNativeBridge.setButton(buttonId, false)
        }
    }

    fun releaseAll() {
        val ids = (0 until pointerButtons.size()).map { pointerButtons.valueAt(it) }
            .filter { it != NO_BUTTON }.toSet()
        if (!previewMode) ids.forEach { PSPNativeBridge.setButton(it, false) }
        pointerButtons.clear()
        pressedIds.clear()
        analogPointerId = INVALID_POINTER
        analogX = 0f
        analogY = 0f
        analogCenterX = analogControl.x
        analogCenterY = analogControl.y
        if (!previewMode) PSPNativeBridge.setAnalog(0f, 0f)
        invalidate()
    }

    private fun vibrate() {
        if (previewMode || vibrationIntensity <= 0) return
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (!vibrator.hasVibrator()) return
        val amplitude = (vibrationIntensity * 2.55f).toInt().coerceIn(1, 255)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(12L, amplitude))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(12L)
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
        const val TOUCH_TARGET_FACTOR = 1.30f
        const val NO_BUTTON = -3
        const val SLIDE_HYSTERESIS = 0.18f
        // Floating analog spawn zone: left 44% of the screen, below 58%
        // height — where the left thumb rests, clear of the D-pad.
        const val ANALOG_ZONE_RIGHT = 0.44f
        const val ANALOG_ZONE_TOP = 0.58f
        const val ANALOG_TRAVEL_FACTOR = 0.72f
        const val ANALOG_CURVE = 1.35
        const val SHOULDER_HALF_W = 1.48f
        const val SHOULDER_HALF_H = 0.68f
        const val PILL_HALF_W = 1.42f
        const val PILL_HALF_H = 0.58f
        const val COLOR_NEUTRAL = 0xFFDCE6F4.toInt()
        const val COLOR_BLUE = 0xFF84C8FF.toInt()
        const val COLOR_GREEN = 0xFF5FD29F.toInt()
        const val COLOR_PURPLE = 0xFFB495FF.toInt()
        const val COLOR_RED = 0xFFFF7084.toInt()
        const val COLOR_MUTED = 0xFF9BA6BE.toInt()
    }
}
