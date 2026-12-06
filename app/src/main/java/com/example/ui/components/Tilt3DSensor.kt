package com.example.ui.components

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Immutable
data class Tilt3DState(
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f
)

/**
 * Streams real low-pass filtered device gravity/accelerometer tilt into Compose
 * so 3D hardware surfaces, specular reflections, and the centerpiece shield
 * respond physically to hand movement in real time.
 */
@Composable
fun rememberDeviceTilt3D(maxAngleDeg: Float = 12f): State<Tilt3DState> {
    val context = LocalContext.current
    val tiltState = remember { mutableStateOf(Tilt3DState()) }

    DisposableEffect(context, maxAngleDeg) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        if (sensorManager == null || sensor == null) {
            return@DisposableEffect onDispose { }
        }

        var smoothPitch = 0f
        var smoothRoll = 0f
        val alpha = 0.14f

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val gx = event.values[0]
                val gy = event.values[1]
                // Normalize hand-held tilt relative to comfortable ~45-degree holding angle
                val targetRoll = (-gx / 9.81f * maxAngleDeg * 1.4f).coerceIn(-maxAngleDeg, maxAngleDeg)
                val targetPitch = ((gy - 5.2f) / 9.81f * maxAngleDeg * 1.4f).coerceIn(-maxAngleDeg, maxAngleDeg)

                smoothRoll += alpha * (targetRoll - smoothRoll)
                smoothPitch += alpha * (targetPitch - smoothPitch)

                tiltState.value = Tilt3DState(
                    pitchDeg = smoothPitch,
                    rollDeg = smoothRoll
                )
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)

        onDispose {
            sensorManager.unregisterListener(listener)
        }
    }

    return tiltState
}
