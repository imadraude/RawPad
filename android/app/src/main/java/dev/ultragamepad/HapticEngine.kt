package dev.ultragamepad

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

class HapticEngine(context: Context) {

    @Volatile
    var enabled: Boolean = true

    private val vibrator: Vibrator? = run {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private val hasVibrator: Boolean = vibrator?.hasVibrator() == true

    private val heavyEffect: VibrationEffect
    private val clickEffect: VibrationEffect
    private val lightEffect: VibrationEffect
    private val tickEffect: VibrationEffect

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            heavyEffect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
            clickEffect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            lightEffect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            tickEffect = VibrationEffect.createOneShot(4L, 55)
        } else {
            heavyEffect = VibrationEffect.createOneShot(16L, 220)
            clickEffect = VibrationEffect.createOneShot(10L, 160)
            lightEffect = VibrationEffect.createOneShot(6L, 110)
            tickEffect = VibrationEffect.createOneShot(4L, 60)
        }
    }

    fun trigger(mask: Int) {
        if (!enabled || !hasVibrator || mask == GamepadLayout.HAPTIC_NONE) return
        val v = vibrator ?: return
        val effect = when {
            (mask and GamepadLayout.HAPTIC_HEAVY) != 0 -> heavyEffect
            (mask and GamepadLayout.HAPTIC_CLICK) != 0 -> clickEffect
            (mask and GamepadLayout.HAPTIC_LIGHT) != 0 -> lightEffect
            (mask and GamepadLayout.HAPTIC_TICK) != 0 -> tickEffect
            else -> return
        }
        v.vibrate(effect)
    }
}
