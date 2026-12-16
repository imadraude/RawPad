package dev.ultragamepad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GamepadLayoutTest {

    private lateinit var layout: GamepadLayout

    @Before
    fun setUp() {
        layout = GamepadLayout()
        layout.resize(2400f, 1080f)
    }

    @Test
    fun floatingLeftStickCapturesOriginAndDeadzoneAndSaturation() {
        val originX = 300f
        val originY = 700f
        val r = layout.leftStickVisual.radius

        // Touch-down sets dynamic origin -> (0, 0)
        layout.onPointerDown(0, originX, originY)
        assertTrue(layout.leftStickVisual.active)
        assertEquals(0, layout.snapshot.lx)
        assertEquals(0, layout.snapshot.ly)

        // Move 5% of radius (inside 10% deadzone) -> still (0, 0), no tick
        val hDead = layout.onPointerMove(0, originX, originY - r * 0.05f)
        assertEquals(0, layout.snapshot.lx)
        assertEquals(0, layout.snapshot.ly)
        assertEquals(GamepadLayout.HAPTIC_NONE, hDead)

        // Move up 50% of radius -> positive Y (XInput Y-up) + HAPTIC_TICK exiting deadzone
        val hActive = layout.onPointerMove(0, originX, originY - r * 0.50f)
        assertTrue("expected ly > 0, got ${layout.snapshot.ly}", layout.snapshot.ly > 10000)
        assertEquals(0, layout.snapshot.lx)
        assertTrue((hActive and GamepadLayout.HAPTIC_TICK) != 0)

        // Move right 90% of radius (>= 85% saturation) -> lx == 32767 + HAPTIC_TICK
        val hSat = layout.onPointerMove(0, originX + r * 0.90f, originY)
        assertEquals(32767, layout.snapshot.lx)
        assertEquals(0, layout.snapshot.ly)
        assertTrue((hSat and GamepadLayout.HAPTIC_TICK) != 0)

        // Release resets stick to neutral
        layout.onPointerUp(0)
        assertFalse(layout.leftStickVisual.active)
        assertEquals(0, layout.snapshot.lx)
        assertEquals(0, layout.snapshot.ly)
    }

    @Test
    fun floatingStickStaysCapturedWhenFingerDriftsIntoDpadZone() {
        val originX = 350f
        val originY = 750f
        layout.onPointerDown(0, originX, originY)

        // Drag straight into the center/top of D-pad circle
        layout.onPointerMove(0, layout.dpadCircle.cx, layout.dpadCircle.cy - 60f)

        val dpadMask = Protocol.BTN_DPAD_UP or
            Protocol.BTN_DPAD_DOWN or
            Protocol.BTN_DPAD_LEFT or
            Protocol.BTN_DPAD_RIGHT
        assertEquals(0, layout.snapshot.buttons and dpadMask)
        assertTrue("expected lx > 32000, got ${layout.snapshot.lx}", layout.snapshot.lx > 32000)
    }

    @Test
    fun abxyVoronoiSectorsHaveNoDeadGapsAndSupportSlide() {
        val cx = layout.abxyCircle.cx
        val cy = layout.abxyCircle.cy

        // Top -> Y
        val hY = layout.onPointerDown(1, cx, cy - 80f)
        assertEquals(Protocol.BTN_Y, layout.snapshot.buttons)
        assertTrue((hY and GamepadLayout.HAPTIC_CLICK) != 0)

        // Slide to Bottom -> A
        val hA = layout.onPointerMove(1, cx, cy + 80f)
        assertEquals(Protocol.BTN_A, layout.snapshot.buttons)
        assertTrue((hA and GamepadLayout.HAPTIC_CLICK) != 0)

        // Slide to Right -> B
        val hB = layout.onPointerMove(1, cx + 80f, cy)
        assertEquals(Protocol.BTN_B, layout.snapshot.buttons)
        assertTrue((hB and GamepadLayout.HAPTIC_CLICK) != 0)

        // Slide to Left -> X
        val hX = layout.onPointerMove(1, cx - 80f, cy)
        assertEquals(Protocol.BTN_X, layout.snapshot.buttons)
        assertTrue((hX and GamepadLayout.HAPTIC_CLICK) != 0)

        // Even dead center of ABXY resolves to a button (no dead gap)
        layout.onPointerMove(1, cx, cy)
        assertTrue(layout.snapshot.buttons != 0)
    }

    @Test
    fun dpadSupportsEightDirectionsIncludingDiagonals() {
        val cx = layout.dpadCircle.cx
        val cy = layout.dpadCircle.cy
        val d = layout.dpadCircle.r * 0.6f

        // 45 degrees up-right
        val hDiag = layout.onPointerDown(2, cx + d, cy - d)
        assertEquals(Protocol.BTN_DPAD_UP or Protocol.BTN_DPAD_RIGHT, layout.snapshot.buttons)
        assertTrue((hDiag and GamepadLayout.HAPTIC_CLICK) != 0)

        // Pure left
        layout.onPointerMove(2, cx - d, cy)
        assertEquals(Protocol.BTN_DPAD_LEFT, layout.snapshot.buttons)
    }

    @Test
    fun shouldersTriggersAndMultiTouchClawWorkSimultaneously() {
        val hLt = layout.onPointerDown(0, 50f, 40f)
        val hRt = layout.onPointerDown(1, 2350f, 40f)
        val hLb = layout.onPointerDown(2, 500f, 40f)
        val hA = layout.onPointerDown(3, layout.abxyCircle.cx, layout.abxyCircle.cy + 80f)

        assertTrue((hLt and GamepadLayout.HAPTIC_HEAVY) != 0)
        assertTrue((hRt and GamepadLayout.HAPTIC_HEAVY) != 0)
        assertTrue((hLb and GamepadLayout.HAPTIC_LIGHT) != 0)
        assertTrue((hA and GamepadLayout.HAPTIC_CLICK) != 0)

        assertEquals(255, layout.snapshot.lt)
        assertEquals(255, layout.snapshot.rt)
        assertEquals(Protocol.BTN_LB or Protocol.BTN_A, layout.snapshot.buttons)

        // Releasing LT keeps RT, LB, A intact
        layout.onPointerUp(0)
        assertEquals(0, layout.snapshot.lt)
        assertEquals(255, layout.snapshot.rt)
        assertEquals(Protocol.BTN_LB or Protocol.BTN_A, layout.snapshot.buttons)
    }

    @Test
    fun onCancelResetsAllInputsImmediately() {
        layout.onPointerDown(0, 50f, 40f) // LT
        layout.onPointerDown(1, 2350f, 40f) // RT
        layout.onPointerDown(2, 300f, 700f) // Left stick
        layout.onPointerMove(2, 500f, 700f)
        layout.onPointerDown(3, layout.abxyCircle.cx, layout.abxyCircle.cy + 80f) // A

        layout.onCancel()

        assertEquals(0, layout.snapshot.buttons)
        assertEquals(0, layout.snapshot.lt)
        assertEquals(0, layout.snapshot.rt)
        assertEquals(0, layout.snapshot.lx)
        assertEquals(0, layout.snapshot.ly)
        assertEquals(0, layout.snapshot.rx)
        assertEquals(0, layout.snapshot.ry)
        assertFalse(layout.leftStickVisual.active)
        assertFalse(layout.rightStickVisual.active)
    }
}
