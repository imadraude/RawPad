package dev.ultragamepad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

class GamepadView(
    context: Context,
    private val haptics: HapticEngine,
    private val transport: UdpTransport,
) : View(context) {

    var onExitRequested: (() -> Unit)? = null

    private val layout = GamepadLayout()
    private val statusRect = RectF()
    private val drawRect = RectF()
    private val fontMetrics = Paint.FontMetrics()

    @Volatile
    private var statusHost: String = ""
    @Volatile
    private var cachedStatusText: String = "…"

    private var exitPointerId: Int = -1
    private var exitDownUptimeMs: Long = 0L
    private var exitProgress: Float = 0f

    private val exitTickRunnable = object : Runnable {
        override fun run() {
            if (exitPointerId == -1) return
            val elapsed = SystemClock.uptimeMillis() - exitDownUptimeMs
            exitProgress = (elapsed / EXIT_HOLD_MS.toFloat()).coerceIn(0f, 1f)
            invalidate()
            if (elapsed >= EXIT_HOLD_MS) {
                exitPointerId = -1
                exitProgress = 0f
                haptics.trigger(GamepadLayout.HAPTIC_HEAVY)
                layout.onCancel()
                pushSnapshot()
                onExitRequested?.invoke()
            } else {
                postOnAnimation(this)
            }
        }
    }

    private val bgPaint = Paint().apply { color = Color.parseColor("#0B0D10") }
    private val zoneFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#161B22")
        style = Paint.Style.FILL
    }
    private val activeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1F6FEB")
        style = Paint.Style.FILL
    }
    private val triggerActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val activeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val stickZoneHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#11161D")
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textAlign = Paint.Align.CENTER
        textSize = 36f
        isFakeBoldText = true
    }
    private val statusTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textAlign = Paint.Align.CENTER
        textSize = 26f
    }
    private val exitProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EF4444")
        style = Paint.Style.FILL
    }

    fun setConnectionInfo(host: String) {
        statusHost = host
        cachedStatusText = "$host • …  (утрим. для виходу)"
        postInvalidate()
    }

    fun updateRtt(rttMs: Int) {
        cachedStatusText = "$statusHost • $rttMs мс  (утрим. для виходу)"
        postInvalidate()
    }

    fun resetInput() {
        exitPointerId = -1
        exitProgress = 0f
        removeCallbacks(exitTickRunnable)
        layout.onCancel()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        layout.resize(wf, hf)
        statusRect.set(0.32f * wf, 0.015f * hf, 0.68f * wf, 0.11f * hf)
        labelPaint.textSize = (hf * 0.036f).coerceIn(22f, 44f)
        statusTextPaint.textSize = (hf * 0.024f).coerceIn(18f, 30f)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && width > 0 && height > 0) {
            val density = resources.displayMetrics.density
            val stripW = (48f * density).toInt().coerceAtMost(width / 4)
            // Android caps exclusion height at 200dp per edge; center on primary thumb area.
            val maxStripH = (200f * density).toInt().coerceAtMost(height)
            val centerY = (height * 0.62f).toInt()
            val topY = (centerY - maxStripH / 2).coerceIn(0, (height - maxStripH).coerceAtLeast(0))
            val botY = (topY + maxStripH).coerceAtMost(height)
            systemGestureExclusionRects = listOf(
                Rect(0, topY, stripW, botY),
                Rect(width - stripW, topY, width, botY),
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            requestUnbufferedDispatch(event)
        }

        var haptic = GamepadLayout.HAPTIC_NONE

        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (exitPointerId == -1 && statusRect.contains(x, y)) {
                    exitPointerId = pid
                    exitDownUptimeMs = SystemClock.uptimeMillis()
                    exitProgress = 0f
                    haptic = GamepadLayout.HAPTIC_LIGHT
                    postOnAnimation(exitTickRunnable)
                } else {
                    haptic = layout.onPointerDown(pid, x, y)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    val x = event.getX(i)
                    val y = event.getY(i)
                    if (pid == exitPointerId) {
                        if (!statusRect.contains(x, y)) {
                            cancelExitHold()
                        }
                    } else {
                        haptic = haptic or layout.onPointerMove(pid, x, y)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                if (pid == exitPointerId) {
                    cancelExitHold()
                } else {
                    haptic = layout.onPointerUp(pid)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelExitHold()
                haptic = layout.onCancel()
            }
        }

        if (haptic != GamepadLayout.HAPTIC_NONE) {
            haptics.trigger(haptic)
        }
        pushSnapshot()
        invalidate()
        return true
    }

    private fun cancelExitHold() {
        exitPointerId = -1
        exitProgress = 0f
        removeCallbacks(exitTickRunnable)
    }

    private fun pushSnapshot() {
        val s = layout.snapshot
        transport.updateState(s.buttons, s.lt, s.rt, s.lx, s.ly, s.rx, s.ry)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val s = layout.snapshot

        // Subtle floating-stick active touch areas
        drawRoundZone(canvas, layout.leftStickZone, stickZoneHintPaint, false, null)
        drawRoundZone(canvas, layout.rightStickZone, stickZoneHintPaint, false, null)

        // Shoulders & Triggers (anchored to top screen edges)
        drawRoundZone(
            canvas,
            layout.ltRect,
            if (s.lt > 0) triggerActivePaint else zoneFillPaint,
            s.lt > 0,
            "LT",
        )
        drawRoundZone(
            canvas,
            layout.lbRect,
            if ((s.buttons and Protocol.BTN_LB) != 0) activeFillPaint else zoneFillPaint,
            (s.buttons and Protocol.BTN_LB) != 0,
            "LB",
        )
        drawRoundZone(
            canvas,
            layout.rtRect,
            if (s.rt > 0) triggerActivePaint else zoneFillPaint,
            s.rt > 0,
            "RT",
        )
        drawRoundZone(
            canvas,
            layout.rbRect,
            if ((s.buttons and Protocol.BTN_RB) != 0) activeFillPaint else zoneFillPaint,
            (s.buttons and Protocol.BTN_RB) != 0,
            "RB",
        )

        // Back / Start
        drawRoundZone(
            canvas,
            layout.backRect,
            if ((s.buttons and Protocol.BTN_BACK) != 0) activeFillPaint else zoneFillPaint,
            (s.buttons and Protocol.BTN_BACK) != 0,
            "BACK",
        )
        drawRoundZone(
            canvas,
            layout.startRect,
            if ((s.buttons and Protocol.BTN_START) != 0) activeFillPaint else zoneFillPaint,
            (s.buttons and Protocol.BTN_START) != 0,
            "START",
        )

        // L3 / R3
        drawCircleButton(canvas, layout.l3Circle, (s.buttons and Protocol.BTN_L3) != 0, "L3")
        drawCircleButton(canvas, layout.r3Circle, (s.buttons and Protocol.BTN_R3) != 0, "R3")

        // D-pad & ABXY
        drawDpad(canvas, s.buttons)
        drawAbxy(canvas, s.buttons)

        // Floating sticks
        drawStick(canvas, layout.leftStickVisual, "L")
        drawStick(canvas, layout.rightStickVisual, "R")

        // Top-center status pill with 600ms long-press exit guard
        drawStatusPill(canvas)
    }

    private fun drawRoundZone(
        canvas: Canvas,
        zone: GamepadLayout.RectZone,
        fill: Paint,
        active: Boolean,
        label: String?,
    ) {
        drawRect.set(zone.left + 4f, zone.top + 4f, zone.right - 4f, zone.bottom - 4f)
        canvas.drawRoundRect(drawRect, 18f, 18f, fill)
        canvas.drawRoundRect(drawRect, 18f, 18f, if (active) activeStrokePaint else strokePaint)
        if (label != null) {
            drawCenteredText(canvas, label, zone.centerX(), zone.centerY(), labelPaint)
        }
    }

    private fun drawCircleButton(
        canvas: Canvas,
        zone: GamepadLayout.CircleZone,
        active: Boolean,
        label: String,
    ) {
        canvas.drawCircle(zone.cx, zone.cy, zone.r, if (active) activeFillPaint else zoneFillPaint)
        canvas.drawCircle(zone.cx, zone.cy, zone.r, if (active) activeStrokePaint else strokePaint)
        drawCenteredText(canvas, label, zone.cx, zone.cy, labelPaint)
    }

    private fun drawDpad(canvas: Canvas, buttons: Int) {
        val c = layout.dpadCircle
        canvas.drawCircle(c.cx, c.cy, c.r, zoneFillPaint)
        canvas.drawCircle(c.cx, c.cy, c.r, strokePaint)

        val step = c.r * 0.54f
        val dotR = c.r * 0.27f
        drawSubPad(canvas, c.cx, c.cy - step, dotR, (buttons and Protocol.BTN_DPAD_UP) != 0, "▲")
        drawSubPad(canvas, c.cx, c.cy + step, dotR, (buttons and Protocol.BTN_DPAD_DOWN) != 0, "▼")
        drawSubPad(canvas, c.cx - step, c.cy, dotR, (buttons and Protocol.BTN_DPAD_LEFT) != 0, "◀")
        drawSubPad(canvas, c.cx + step, c.cy, dotR, (buttons and Protocol.BTN_DPAD_RIGHT) != 0, "▶")
    }

    private fun drawAbxy(canvas: Canvas, buttons: Int) {
        val c = layout.abxyCircle
        canvas.drawCircle(c.cx, c.cy, c.r, zoneFillPaint)
        canvas.drawCircle(c.cx, c.cy, c.r, strokePaint)

        val step = c.r * 0.54f
        val dotR = c.r * 0.29f
        drawSubPad(canvas, c.cx, c.cy - step, dotR, (buttons and Protocol.BTN_Y) != 0, "Y")
        drawSubPad(canvas, c.cx + step, c.cy, dotR, (buttons and Protocol.BTN_B) != 0, "B")
        drawSubPad(canvas, c.cx, c.cy + step, dotR, (buttons and Protocol.BTN_A) != 0, "A")
        drawSubPad(canvas, c.cx - step, c.cy, dotR, (buttons and Protocol.BTN_X) != 0, "X")
    }

    private fun drawSubPad(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        active: Boolean,
        label: String,
    ) {
        canvas.drawCircle(cx, cy, r, if (active) activeFillPaint else bgPaint)
        canvas.drawCircle(cx, cy, r, if (active) activeStrokePaint else strokePaint)
        drawCenteredText(canvas, label, cx, cy, labelPaint)
    }

    private fun drawStick(canvas: Canvas, stick: GamepadLayout.StickVisualState, tag: String) {
        canvas.drawCircle(stick.baseX, stick.baseY, stick.radius, zoneFillPaint)
        canvas.drawCircle(
            stick.baseX,
            stick.baseY,
            stick.radius,
            if (stick.active) activeStrokePaint else strokePaint,
        )
        val knobR = stick.radius * 0.42f
        canvas.drawCircle(
            stick.knobX,
            stick.knobY,
            knobR,
            if (stick.active) activeFillPaint else bgPaint,
        )
        canvas.drawCircle(
            stick.knobX,
            stick.knobY,
            knobR,
            if (stick.active) activeStrokePaint else strokePaint,
        )
        drawCenteredText(canvas, tag, stick.knobX, stick.knobY, labelPaint)
    }

    private fun drawStatusPill(canvas: Canvas) {
        canvas.drawRoundRect(statusRect, 20f, 20f, zoneFillPaint)
        if (exitProgress > 0f) {
            drawRect.set(
                statusRect.left,
                statusRect.top,
                statusRect.left + statusRect.width() * exitProgress,
                statusRect.bottom,
            )
            canvas.drawRoundRect(drawRect, 20f, 20f, exitProgressPaint)
        }
        canvas.drawRoundRect(statusRect, 20f, 20f, strokePaint)

        val text = if (exitProgress > 0f) EXIT_HOLD_LABEL else cachedStatusText
        drawCenteredText(canvas, text, statusRect.centerX(), statusRect.centerY(), statusTextPaint)
    }

    private fun drawCenteredText(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
        paint.getFontMetrics(fontMetrics)
        val baseline = y - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
        canvas.drawText(text, x, baseline, paint)
    }

    companion object {
        private const val EXIT_HOLD_MS = 600L
        private const val EXIT_HOLD_LABEL = "Вихід…"
    }
}
