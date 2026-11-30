package com.llamaport.app.ui.glass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.view.Surface
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.llamaport.app.ui.motion.LocalReducedMotion
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

@Immutable
data class LightDirection(
    val x: Float = LightSourceController.DEFAULT_X,
    val y: Float = LightSourceController.DEFAULT_Y,
) {
    /** Angle in radians for directional edge highlight shaders (defaults to ~30°). */
    val angleRad: Float get() = atan2(y, x)
}

/**
 * Gravity-sensor world light source adapted from QWEA0/Liquid-Glass-Android.
 *
 * Defaults to a fixed 30°/210° diagonal vector ([DEFAULT_X], [DEFAULT_Y]) matching
 * iOS 26 Liquid Glass dual-lobe rim highlights. When sensor highlights are enabled,
 * a single reference-counted sensor subscription drives all glass surfaces and
 * unregisters automatically when paused or disabled so idle / 120 Hz frames stay free.
 */
internal object LightSourceController : SensorEventListener {
    const val DEFAULT_X = 0.866f
    const val DEFAULT_Y = 0.5f

    private const val SMOOTHING = 0.14f
    private const val NOTIFY_EPSILON = 0.008f

    private var lightDirX = DEFAULT_X
    private var lightDirY = DEFAULT_Y
    private var lastNotifiedX = DEFAULT_X
    private var lastNotifiedY = DEFAULT_Y

    private val listeners = LinkedHashSet<(LightDirection) -> Unit>()
    private var sensorManager: SensorManager? = null
    private var windowManager: WindowManager? = null
    private var appContext: Context? = null
    private var registered = false

    fun register(context: Context, listener: (LightDirection) -> Unit) {
        synchronized(listeners) {
            listeners.add(listener)
            listener(LightDirection(lastNotifiedX, lastNotifiedY))
            if (!registered) {
                val app = context.applicationContext
                val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
                val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
                    ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                    ?: return
                appContext = app
                windowManager = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
                sensorManager = sm
                registered = true
            }
        }
    }

    fun unregister(listener: (LightDirection) -> Unit) {
        synchronized(listeners) {
            listeners.remove(listener)
            if (listeners.isEmpty() && registered) {
                sensorManager?.unregisterListener(this)
                sensorManager = null
                windowManager = null
                appContext = null
                registered = false
                lightDirX = DEFAULT_X
                lightDirY = DEFAULT_Y
                lastNotifiedX = DEFAULT_X
                lastNotifiedY = DEFAULT_Y
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun currentRotation(): Int {
        val ctx = appContext ?: return Surface.ROTATION_0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { ctx.display?.rotation }.getOrNull()?.let { return it }
        }
        return runCatching { windowManager?.defaultDisplay?.rotation }.getOrNull() ?: Surface.ROTATION_0
    }

    override fun onSensorChanged(event: SensorEvent) {
        val gx = event.values[0]
        val gy = event.values[1]
        val ux: Float
        val uy: Float
        when (currentRotation()) {
            Surface.ROTATION_90 -> {
                ux = -gy
                uy = gx
            }
            Surface.ROTATION_180 -> {
                ux = -gx
                uy = -gy
            }
            Surface.ROTATION_270 -> {
                ux = gy
                uy = -gx
            }
            else -> {
                ux = gx
                uy = gy
            }
        }

        val planar = sqrt(ux * ux + uy * uy)
        val tilt = (planar / SensorManager.GRAVITY_EARTH).coerceIn(0f, 1f)

        var tx = DEFAULT_X
        var ty = DEFAULT_Y
        if (planar > 0.5f) {
            val inv = 1f / planar
            val sx = -ux * inv
            val sy = uy * inv
            tx = sx * tilt + DEFAULT_X * (1f - tilt)
            ty = sy * tilt + DEFAULT_Y * (1f - tilt)
        }
        val len = sqrt(tx * tx + ty * ty)
        if (len > 1e-4f) {
            tx /= len
            ty /= len
        }

        var nx = lightDirX + (tx - lightDirX) * SMOOTHING
        var ny = lightDirY + (ty - lightDirY) * SMOOTHING
        val nLen = sqrt(nx * nx + ny * ny)
        if (nLen > 1e-4f) {
            nx /= nLen
            ny /= nLen
        }
        lightDirX = nx
        lightDirY = ny

        if (abs(nx - lastNotifiedX) > NOTIFY_EPSILON || abs(ny - lastNotifiedY) > NOTIFY_EPSILON) {
            lastNotifiedX = nx
            lastNotifiedY = ny
            val next = LightDirection(nx, ny)
            val snapshot = synchronized(listeners) { listeners.toList() }
            snapshot.forEach { it(next) }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

internal fun isPowerSaveActive(context: Context): Boolean {
    val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    return pm?.isPowerSaveMode == true
}

/**
 * Observes the global light direction when [enabled] is true, respecting reduced
 * motion, power-save mode and activity lifecycle.
 */
@Composable
internal fun rememberGlassLightDirection(enabled: Boolean): State<LightDirection> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reducedMotion = LocalReducedMotion.current
    val state = remember { mutableStateOf(LightDirection()) }

    DisposableEffect(context, lifecycleOwner, enabled, reducedMotion) {
        val powerSave = isPowerSaveActive(context)
        val active = enabled && !reducedMotion && !powerSave
        if (!active) {
            state.value = LightDirection()
            return@DisposableEffect onDispose {}
        }

        val callback: (LightDirection) -> Unit = { dir -> state.value = dir }
        var attached = false

        fun updateForLifecycle(event: Lifecycle.Event? = null) {
            val isResumed = when (event) {
                Lifecycle.Event.ON_RESUME -> true
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                Lifecycle.Event.ON_DESTROY -> false
                else -> lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
            if (isResumed && !attached) {
                attached = true
                LightSourceController.register(context, callback)
            } else if (!isResumed && attached) {
                attached = false
                LightSourceController.unregister(callback)
                state.value = LightDirection()
            }
        }

        updateForLifecycle()
        val observer = LifecycleEventObserver { _, event -> updateForLifecycle(event) }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (attached) {
                LightSourceController.unregister(callback)
            }
        }
    }

    return state
}
