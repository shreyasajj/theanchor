package com.anchor.ui.lock

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.anchor.domain.BreathVibrationPlanner
import com.anchor.domain.VibrationPlan
import com.anchor.domain.VibrationStyle

/** Plays the breath's waveforms. A seam, so the sit can be tested without a motor. */
interface BreathHaptics {
    val amplitudeControl: Boolean

    /** Replaces whatever is playing with [plan]. */
    fun play(plan: VibrationPlan)

    fun stop()

    /** A few seconds of [style], so it can be felt from Settings. */
    fun preview(style: VibrationStyle) {
        val plan = BreathVibrationPlanner.plan(style, PREVIEW_MILLIS, amplitudeControl)
        if (plan.isSilent) stop() else play(plan)
    }

    companion object {
        const val PREVIEW_MILLIS = 3_000L
    }
}

/** The phone's default vibrator. */
class AndroidBreathHaptics(context: Context) : BreathHaptics {

    private val vibrator: Vibrator? =
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator

    override val amplitudeControl: Boolean
        get() = vibrator?.hasAmplitudeControl() == true

    override fun play(plan: VibrationPlan) {
        val motor = vibrator ?: return
        if (plan.isSilent) {
            motor.cancel()
            return
        }
        motor.vibrate(VibrationEffect.createWaveform(plan.timings, plan.amplitudes, -1))
    }

    override fun stop() {
        vibrator?.cancel()
    }
}

/** A [BreathHaptics] for this screen. The caller decides when the motor stops. */
@Composable
fun rememberBreathHaptics(): BreathHaptics {
    val context = LocalContext.current
    return remember(context) { AndroidBreathHaptics(context) }
}

/**
 * Keeps the screen on while in the composition, at [brightness] (0..1), and
 * hands both back when it leaves. A sit is followed with eyes half closed:
 * the screen dimming and locking mid-breath used to stop the guide.
 */
@Composable
fun KeepScreenOnDimmed(brightness: Float = SIT_BRIGHTNESS) {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity, brightness) {
        val window = activity.window
        val before = window.attributes.screenBrightness
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = brightness }
        onDispose {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.attributes = window.attributes.apply { screenBrightness = before }
        }
    }
}

/** Low enough to save the battery, bright enough to read the count. */
const val SIT_BRIGHTNESS = 0.08f

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
