// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.sensor

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource

class PhoneMotionSource(
    private val sensorManager: SensorManager,
    private val rotationSupplier: () -> Int = { DEFAULT_ROTATION },
    private val rateLimiter: MotionRateLimiter = MotionRateLimiter(),
    private val sensorDispatch: SensorDispatch = HandlerThreadSensorDispatch("PhoneMotionSensor"),
    private val nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) : AbstractStateSource<MotionStreamState>(MotionStreamState.Disabled) {
    fun interface Emit {
        fun emit(
            sample: MotionRateLimiter.MotionSample,
            timestampDeltaUs: Int,
        )
    }

    // Allocation-free primitive callback for the 250 Hz gyro hot path (no MotionSample boxing).
    fun interface PrimitiveEmit {
        fun emit(
            gyroX: Short,
            gyroY: Short,
            gyroZ: Short,
            accelX: Short,
            accelY: Short,
            accelZ: Short,
            timestampDeltaUs: Int,
        )
    }

    private val gyro: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accel: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    init {
        setState(if (gyro == null) MotionStreamState.Disabled else MotionStreamState.Stopped)
    }

    val isAvailable: Boolean get() = gyro != null

    val isStreaming: Boolean get() = started

    val isStalled: Boolean get() = state.value == MotionStreamState.Stalled

    @Volatile private var lastGyroMonoMs: Long = 0L

    @Volatile private var emit: Emit? = null

    @Volatile private var primitiveEmit: PrimitiveEmit? = null

    @Volatile private var started = false

    @Volatile private var accelX: Short = 0

    @Volatile private var accelY: Short = 0

    @Volatile private var accelZ: Short = 0

    // Gate first gyro emission until accel reports; otherwise wire ships (0,0,0) read as zero-gravity.
    @Volatile private var accelSeen: Boolean = false

    @Volatile private var stallTickHandler: android.os.Handler? = null

    @Volatile private var stallTickRunnable: Runnable? = null

    private val remapScratch = FloatArray(3)

    private val loggedUnknownRotations = HashSet<Int>()

    private inner class PhoneSensorListener : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> onAccel(event.values)
                Sensor.TYPE_GYROSCOPE -> onGyro(event.values)
            }
        }

        override fun onAccuracyChanged(
            sensor: Sensor?,
            accuracy: Int,
        ) = Unit
    }

    private val listener = PhoneSensorListener()

    fun start(emit: Emit) {
        if (started || gyro == null) return
        this.emit = emit
        this.primitiveEmit = null
        beginListening()
    }

    fun startPrimitive(emit: PrimitiveEmit) {
        if (started || gyro == null) return
        this.emit = null
        this.primitiveEmit = emit
        beginListening()
    }

    private fun beginListening() {
        started = true
        // 4-arg registerListener moves callbacks off the UI thread.
        val handler = sensorDispatch.acquire()
        stallTickHandler = handler
        sensorManager.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME, handler)
        accel?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME, handler)
        }
        setState(MotionStreamState.Streaming)
        scheduleStallTick(handler)
        Log.i(TAG, "Phone motion source started (gyro=${gyro?.name}, accel=${accel?.name})")
    }

    fun stop() {
        if (!started) return
        started = false
        stallTickRunnable?.let { stallTickHandler?.removeCallbacks(it) }
        stallTickRunnable = null
        stallTickHandler = null
        sensorManager.unregisterListener(listener)
        sensorDispatch.release()
        emit = null
        primitiveEmit = null
        rateLimiter.clearAll()
        accelX = 0
        accelY = 0
        accelZ = 0
        accelSeen = false
        lastGyroMonoMs = 0L
        setState(if (gyro == null) MotionStreamState.Disabled else MotionStreamState.Stopped)
    }

    internal fun onAccel(values: FloatArray) {
        if (values.size < 3) return
        // Re-read rotation per sample: activity configChanges swallow landscape flips.
        val rotation = rotationSupplier()
        val result = remapLandscape(values[0], values[1], values[2], rotation, remapScratch)
        if (result is RemapResult.Fallback) onUnknownRotation(result.unknownRotation)
        accelX = accelMssToWire(remapScratch[0])
        accelY = accelMssToWire(remapScratch[1])
        accelZ = accelMssToWire(remapScratch[2])
        accelSeen = true
    }

    internal fun onGyro(values: FloatArray) {
        if (values.size < 3) return
        if (accel != null && !accelSeen) return
        lastGyroMonoMs = nowMs()
        if (state.value == MotionStreamState.Stalled) {
            setState(MotionStreamState.Streaming)
        }
        val primCb = primitiveEmit
        val sampleCb = emit
        if (primCb == null && sampleCb == null) return
        val deltaUs = rateLimiter.admitDeltaUs(SINGLE_VIRTUAL_CONTROLLER)
        if (deltaUs == MotionRateLimiter.RATE_LIMITED) return
        val wireDeltaUs = deltaUs.toInt()
        val rotation = rotationSupplier()
        val result = remapLandscape(values[0], values[1], values[2], rotation, remapScratch)
        if (result is RemapResult.Fallback) onUnknownRotation(result.unknownRotation)
        val gx = gyroRadToWire(-remapScratch[0])
        val gy = gyroRadToWire(remapScratch[1])
        val gz = gyroRadToWire(remapScratch[2])
        if (primCb != null) {
            primCb.emit(gx, gy, gz, accelX, accelY, accelZ, wireDeltaUs)
        } else {
            sampleCb?.emit(
                MotionRateLimiter.MotionSample(gx, gy, gz, accelX, accelY, accelZ),
                wireDeltaUs,
            )
        }
    }

    private fun onUnknownRotation(rotation: Int) {
        if (loggedUnknownRotations.add(rotation)) {
            Log.w(
                TAG,
                "remapLandscape: unknown rotation=$rotation, falling back to ROTATION_90 remap",
            )
        }
    }

    private fun scheduleStallTick(handler: android.os.Handler) {
        val tick = Runnable { stallTick(handler) }
        stallTickRunnable = tick
        handler.postDelayed(tick, STALL_TICK_MS)
    }

    // One stall check: a gyro that has gone quiet reads Stalled until it reports again, and a
    // tick that outlived stop() neither publishes nor re-arms.
    internal fun stallTick(handler: android.os.Handler) {
        if (!started) return
        val next = deriveMotionStreamState(gyro != null, started, lastGyroMonoMs, nowMs())
        if (state.value != next) setState(next)
        scheduleStallTick(handler)
    }

    companion object {
        private const val TAG = "PhoneMotionSource"
        const val SINGLE_VIRTUAL_CONTROLLER = 0

        const val DEFAULT_ROTATION = 0

        const val STALL_WINDOW_MS = 1500L

        const val STALL_TICK_MS = 500L
    }
}

internal fun deriveMotionStreamState(
    gyroPresent: Boolean,
    started: Boolean,
    lastGyroMonoMs: Long,
    nowMonoMs: Long,
): MotionStreamState =
    when {
        !gyroPresent -> MotionStreamState.Disabled
        !started -> MotionStreamState.Stopped
        lastGyroMonoMs == 0L -> MotionStreamState.Stalled
        nowMonoMs - lastGyroMonoMs > PhoneMotionSource.STALL_WINDOW_MS -> MotionStreamState.Stalled
        else -> MotionStreamState.Streaming
    }

enum class MotionStreamState { Disabled, Stopped, Streaming, Stalled }
