package dev.ultragamepad

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

class GamepadLayout {

    companion object {
        const val HAPTIC_NONE = 0
        const val HAPTIC_CLICK = 1
        const val HAPTIC_HEAVY = 2
        const val HAPTIC_LIGHT = 4
        const val HAPTIC_TICK = 8

        private const val MAX_POINTERS = 10
        private const val DEADZONE = 0.10f
        private const val SATURATION = 0.85f

        private const val ROLE_NONE = 0
        private const val ROLE_BUTTON = 1
        private const val ROLE_LT = 2
        private const val ROLE_RT = 3
        private const val ROLE_ABXY = 4
        private const val ROLE_DPAD = 5
        private const val ROLE_LEFT_STICK = 6
        private const val ROLE_RIGHT_STICK = 7

        private const val STICK_DEADZONE = 0
        private const val STICK_ACTIVE = 1
        private const val STICK_SATURATED = 2
    }

    class RectZone(
        var left: Float = 0f,
        var top: Float = 0f,
        var right: Float = 0f,
        var bottom: Float = 0f,
    ) {
        fun set(l: Float, t: Float, r: Float, b: Float) {
            left = l
            top = t
            right = r
            bottom = b
        }

        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= right && y >= top && y <= bottom

        fun centerX(): Float = (left + right) * 0.5f
        fun centerY(): Float = (top + bottom) * 0.5f
    }

    class CircleZone(
        var cx: Float = 0f,
        var cy: Float = 0f,
        var r: Float = 0f,
    ) {
        fun set(x: Float, y: Float, radius: Float) {
            cx = x
            cy = y
            r = radius
        }

        fun contains(x: Float, y: Float): Boolean {
            val dx = x - cx
            val dy = y - cy
            return dx * dx + dy * dy <= r * r
        }
    }

    class StickVisualState(
        var active: Boolean = false,
        var baseX: Float = 0f,
        var baseY: Float = 0f,
        var knobX: Float = 0f,
        var knobY: Float = 0f,
        var radius: Float = 1f,
    )

    class LayoutSnapshot(
        var buttons: Int = 0,
        var lt: Int = 0,
        var rt: Int = 0,
        var lx: Int = 0,
        var ly: Int = 0,
        var rx: Int = 0,
        var ry: Int = 0,
    ) {
        fun reset() {
            buttons = 0
            lt = 0
            rt = 0
            lx = 0
            ly = 0
            rx = 0
            ry = 0
        }
    }

    val snapshot = LayoutSnapshot()
    val leftStickVisual = StickVisualState()
    val rightStickVisual = StickVisualState()

    val ltRect = RectZone()
    val lbRect = RectZone()
    val rtRect = RectZone()
    val rbRect = RectZone()
    val backRect = RectZone()
    val startRect = RectZone()
    val leftStickZone = RectZone()
    val rightStickZone = RectZone()
    val dpadCircle = CircleZone()
    val abxyCircle = CircleZone()
    val l3Circle = CircleZone()
    val r3Circle = CircleZone()

    private var width = 0f
    private var height = 0f
    private var leftStickIdleX = 0f
    private var leftStickIdleY = 0f
    private var rightStickIdleX = 0f
    private var rightStickIdleY = 0f
    private var leftStickZoneState = STICK_DEADZONE
    private var rightStickZoneState = STICK_DEADZONE

    private val pointerIds = IntArray(MAX_POINTERS) { -1 }
    private val pointerRoles = IntArray(MAX_POINTERS) { ROLE_NONE }
    private val pointerButtons = IntArray(MAX_POINTERS) { 0 }
    private val pointerLt = IntArray(MAX_POINTERS) { 0 }
    private val pointerRt = IntArray(MAX_POINTERS) { 0 }

    fun resize(w: Float, h: Float) {
        width = w
        height = h

        ltRect.set(0.00f * w, 0.00f * h, 0.15f * w, 0.20f * h)
        lbRect.set(0.15f * w, 0.00f * h, 0.28f * w, 0.18f * h)
        rtRect.set(0.85f * w, 0.00f * h, 1.00f * w, 0.20f * h)
        rbRect.set(0.72f * w, 0.00f * h, 0.85f * w, 0.18f * h)

        backRect.set(0.37f * w, 0.14f * h, 0.46f * w, 0.25f * h)
        startRect.set(0.54f * w, 0.14f * h, 0.63f * w, 0.25f * h)

        leftStickZone.set(0.00f * w, 0.24f * h, 0.33f * w, 1.00f * h)
        rightStickZone.set(0.54f * w, 0.56f * h, 0.86f * w, 1.00f * h)

        dpadCircle.set(0.39f * w, 0.72f * h, 0.15f * h)
        abxyCircle.set(0.84f * w, 0.47f * h, 0.19f * h)
        l3Circle.set(0.34f * w, 0.42f * h, 0.065f * h)
        r3Circle.set(0.66f * w, 0.42f * h, 0.065f * h)

        val stickRadius = (0.155f * h).coerceAtLeast(1f)
        leftStickIdleX = 0.165f * w
        leftStickIdleY = 0.66f * h
        rightStickIdleX = 0.67f * w
        rightStickIdleY = 0.78f * h

        leftStickVisual.radius = stickRadius
        rightStickVisual.radius = stickRadius
        if (!leftStickVisual.active) {
            leftStickVisual.baseX = leftStickIdleX
            leftStickVisual.baseY = leftStickIdleY
            leftStickVisual.knobX = leftStickIdleX
            leftStickVisual.knobY = leftStickIdleY
        }
        if (!rightStickVisual.active) {
            rightStickVisual.baseX = rightStickIdleX
            rightStickVisual.baseY = rightStickIdleY
            rightStickVisual.knobX = rightStickIdleX
            rightStickVisual.knobY = rightStickIdleY
        }
    }

    fun onPointerDown(pointerId: Int, x: Float, y: Float): Int {
        val slot = findSlot(pointerId).let { if (it >= 0) it else allocSlot(pointerId) }
        if (slot < 0) return HAPTIC_NONE

        var haptic = HAPTIC_NONE
        clearSlot(slot)
        pointerIds[slot] = pointerId

        when {
            ltRect.contains(x, y) -> {
                pointerRoles[slot] = ROLE_LT
                pointerLt[slot] = 255
                haptic = HAPTIC_HEAVY
            }
            rtRect.contains(x, y) -> {
                pointerRoles[slot] = ROLE_RT
                pointerRt[slot] = 255
                haptic = HAPTIC_HEAVY
            }
            lbRect.contains(x, y) -> {
                pointerRoles[slot] = ROLE_BUTTON
                pointerButtons[slot] = Protocol.BTN_LB
                haptic = HAPTIC_LIGHT
            }
            rbRect.contains(x, y) -> {
                pointerRoles[slot] = ROLE_BUTTON
                pointerButtons[slot] = Protocol.BTN_RB
                haptic = HAPTIC_LIGHT
            }
            backRect.contains(x, y) -> {
                pointerRoles[slot] = ROLE_BUTTON
                pointerButtons[slot] = Protocol.BTN_BACK
                haptic = HAPTIC_CLICK
            }
            startRect.contains(x, y) -> {
                pointerRoles[slot] = ROLE_BUTTON
                pointerButtons[slot] = Protocol.BTN_START
                haptic = HAPTIC_CLICK
            }
            l3Circle.contains(x, y) -> {
                pointerRoles[slot] = ROLE_BUTTON
                pointerButtons[slot] = Protocol.BTN_L3
                haptic = HAPTIC_CLICK
            }
            r3Circle.contains(x, y) -> {
                pointerRoles[slot] = ROLE_BUTTON
                pointerButtons[slot] = Protocol.BTN_R3
                haptic = HAPTIC_CLICK
            }
            abxyCircle.contains(x, y) -> {
                pointerRoles[slot] = ROLE_ABXY
                pointerButtons[slot] = resolveAbxySector(x, y)
                haptic = HAPTIC_CLICK
            }
            dpadCircle.contains(x, y) -> {
                pointerRoles[slot] = ROLE_DPAD
                val dir = resolveDpadSector(x, y)
                pointerButtons[slot] = dir
                if (dir != 0) haptic = HAPTIC_CLICK
            }
            leftStickZone.contains(x, y) && !leftStickVisual.active -> {
                pointerRoles[slot] = ROLE_LEFT_STICK
                leftStickVisual.active = true
                leftStickVisual.baseX = x
                leftStickVisual.baseY = y
                leftStickVisual.knobX = x
                leftStickVisual.knobY = y
                leftStickZoneState = STICK_DEADZONE
                snapshot.lx = 0
                snapshot.ly = 0
            }
            rightStickZone.contains(x, y) && !rightStickVisual.active -> {
                pointerRoles[slot] = ROLE_RIGHT_STICK
                rightStickVisual.active = true
                rightStickVisual.baseX = x
                rightStickVisual.baseY = y
                rightStickVisual.knobX = x
                rightStickVisual.knobY = y
                rightStickZoneState = STICK_DEADZONE
                snapshot.rx = 0
                snapshot.ry = 0
            }
            else -> {
                pointerIds[slot] = -1
            }
        }

        recomputeDigital()
        return haptic
    }

    fun onPointerMove(pointerId: Int, x: Float, y: Float): Int {
        val slot = findSlot(pointerId)
        if (slot < 0) return HAPTIC_NONE

        var haptic = HAPTIC_NONE
        when (pointerRoles[slot]) {
            ROLE_LEFT_STICK -> {
                haptic = updateStick(x, y, leftStickVisual, isLeft = true)
            }
            ROLE_RIGHT_STICK -> {
                haptic = updateStick(x, y, rightStickVisual, isLeft = false)
            }
            ROLE_ABXY -> {
                val prev = pointerButtons[slot]
                val next = resolveAbxySector(x, y)
                if (next != prev) {
                    pointerButtons[slot] = next
                    if (next != 0) haptic = HAPTIC_CLICK
                }
            }
            ROLE_DPAD -> {
                val prev = pointerButtons[slot]
                val next = resolveDpadSector(x, y)
                if (next != prev) {
                    pointerButtons[slot] = next
                    if (next != 0) haptic = HAPTIC_CLICK
                }
            }
        }

        recomputeDigital()
        return haptic
    }

    fun onPointerUp(pointerId: Int): Int {
        val slot = findSlot(pointerId)
        if (slot < 0) return HAPTIC_NONE

        when (pointerRoles[slot]) {
            ROLE_LEFT_STICK -> resetLeftStick()
            ROLE_RIGHT_STICK -> resetRightStick()
        }

        clearSlot(slot)
        recomputeDigital()
        return HAPTIC_NONE
    }

    fun onCancel(): Int {
        for (i in 0 until MAX_POINTERS) {
            clearSlot(i)
        }
        resetLeftStick()
        resetRightStick()
        snapshot.reset()
        return HAPTIC_NONE
    }

    private fun updateStick(
        x: Float,
        y: Float,
        visual: StickVisualState,
        isLeft: Boolean,
    ): Int {
        val dx = x - visual.baseX
        val dy = y - visual.baseY
        val dist = hypot(dx, dy)
        val r = visual.radius

        if (dist > r && dist > 0f) {
            val scale = r / dist
            visual.knobX = visual.baseX + dx * scale
            visual.knobY = visual.baseY + dy * scale
        } else {
            visual.knobX = x
            visual.knobY = y
        }

        val normDist = dist / r
        val mag: Float
        val newState: Int
        if (normDist <= DEADZONE || dist == 0f) {
            mag = 0f
            newState = STICK_DEADZONE
        } else if (normDist >= SATURATION) {
            mag = 1f
            newState = STICK_SATURATED
        } else {
            mag = (normDist - DEADZONE) / (SATURATION - DEADZONE)
            newState = STICK_ACTIVE
        }

        val prevState = if (isLeft) leftStickZoneState else rightStickZoneState
        if (isLeft) leftStickZoneState = newState else rightStickZoneState = newState

        var haptic = HAPTIC_NONE
        if ((prevState == STICK_DEADZONE && newState != STICK_DEADZONE) ||
            (prevState != STICK_SATURATED && newState == STICK_SATURATED)
        ) {
            haptic = HAPTIC_TICK
        }

        val axisX = if (mag == 0f) 0 else toAxisI16((dx / dist) * mag)
        val axisY = if (mag == 0f) 0 else toAxisI16((-dy / dist) * mag)

        if (isLeft) {
            snapshot.lx = axisX
            snapshot.ly = axisY
        } else {
            snapshot.rx = axisX
            snapshot.ry = axisY
        }

        return haptic
    }

    private fun toAxisI16(v: Float): Int =
        if (v >= 0f) {
            (v * 32767f).roundToInt().coerceAtMost(32767)
        } else {
            (v * 32768f).roundToInt().coerceAtLeast(-32768)
        }

    private fun resolveAbxySector(x: Float, y: Float): Int {
        val dx = x - abxyCircle.cx
        val dy = y - abxyCircle.cy
        return if (abs(dx) > abs(dy)) {
            if (dx >= 0f) Protocol.BTN_B else Protocol.BTN_X
        } else {
            if (dy < 0f) Protocol.BTN_Y else Protocol.BTN_A
        }
    }

    private fun resolveDpadSector(x: Float, y: Float): Int {
        val dx = x - dpadCircle.cx
        val dy = y - dpadCircle.cy
        val dist = hypot(dx, dy)
        if (dist < dpadCircle.r * 0.18f) return 0

        val deg = (Math.toDegrees(atan2(-dy.toDouble(), dx.toDouble())) + 360.0) % 360.0
        return when {
            deg < 22.5 || deg >= 337.5 -> Protocol.BTN_DPAD_RIGHT
            deg < 67.5 -> Protocol.BTN_DPAD_UP or Protocol.BTN_DPAD_RIGHT
            deg < 112.5 -> Protocol.BTN_DPAD_UP
            deg < 157.5 -> Protocol.BTN_DPAD_UP or Protocol.BTN_DPAD_LEFT
            deg < 202.5 -> Protocol.BTN_DPAD_LEFT
            deg < 247.5 -> Protocol.BTN_DPAD_DOWN or Protocol.BTN_DPAD_LEFT
            deg < 292.5 -> Protocol.BTN_DPAD_DOWN
            else -> Protocol.BTN_DPAD_DOWN or Protocol.BTN_DPAD_RIGHT
        }
    }

    private fun resetLeftStick() {
        leftStickVisual.active = false
        leftStickVisual.baseX = leftStickIdleX
        leftStickVisual.baseY = leftStickIdleY
        leftStickVisual.knobX = leftStickIdleX
        leftStickVisual.knobY = leftStickIdleY
        leftStickZoneState = STICK_DEADZONE
        snapshot.lx = 0
        snapshot.ly = 0
    }

    private fun resetRightStick() {
        rightStickVisual.active = false
        rightStickVisual.baseX = rightStickIdleX
        rightStickVisual.baseY = rightStickIdleY
        rightStickVisual.knobX = rightStickIdleX
        rightStickVisual.knobY = rightStickIdleY
        rightStickZoneState = STICK_DEADZONE
        snapshot.rx = 0
        snapshot.ry = 0
    }

    private fun recomputeDigital() {
        var buttons = 0
        var lt = 0
        var rt = 0
        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] != -1) {
                buttons = buttons or pointerButtons[i]
                if (pointerLt[i] > lt) lt = pointerLt[i]
                if (pointerRt[i] > rt) rt = pointerRt[i]
            }
        }
        snapshot.buttons = buttons
        snapshot.lt = lt
        snapshot.rt = rt
    }

    private fun findSlot(pointerId: Int): Int {
        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] == pointerId) return i
        }
        return -1
    }

    private fun allocSlot(pointerId: Int): Int {
        for (i in 0 until MAX_POINTERS) {
            if (pointerIds[i] == -1) {
                pointerIds[i] = pointerId
                return i
            }
        }
        return -1
    }

    private fun clearSlot(slot: Int) {
        pointerIds[slot] = -1
        pointerRoles[slot] = ROLE_NONE
        pointerButtons[slot] = 0
        pointerLt[slot] = 0
        pointerRt[slot] = 0
    }
}
