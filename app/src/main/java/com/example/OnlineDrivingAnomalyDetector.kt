package com.example

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AnomalyEvaluation(
    val anomalyScore: Int,
    val zScore: Float,
    val isAnomalyDetected: Boolean,
    val drivingStyle: DrivingStyleClass,
    val baselineProgress: Float,
    val baselineSampleCount: Int,
)

/**
 * Pure on-device unsupervised online ML detector.
 *
 * Uses Welford's online algorithm to continuously learn the specific phone mount, vehicle
 * suspension, and cabin acoustic baseline directly on the phone (zero cloud dependency).
 * Computes a diagonal Mahalanobis-like anomaly score across key motion & acoustic features
 * plus an exponentially smoothed driving-style classification.
 */
class OnlineDrivingAnomalyDetector(
    private val warmupSamples: Int = DEFAULT_WARMUP_SAMPLES,
) {
    private var sampleCount = 0
    private val mean = DoubleArray(TRACKED_DIMS)
    private val m2 = DoubleArray(TRACKED_DIMS)

    private var emaAggression = 0f
    private var emaInitialized = false

    @Synchronized
    fun evaluate(
        features: MlFeatureVector,
        snapshot: TelemetrySnapshot,
    ): AnomalyEvaluation {
        val x = doubleArrayOf(
            features.vibrationRms.toDouble(),
            features.verticalPeak.toDouble(),
            features.accelJerk.toDouble(),
            features.gyroMag.toDouble(),
            features.audioRms.toDouble(),
        )

        // Compute diagonal Mahalanobis-like z-score against learned baseline BEFORE updating
        // so extreme spikes don't mask themselves in the current sample.
        val zScore = if (sampleCount >= MIN_STATS_SAMPLES) {
            var sumSq = 0.0
            for (i in 0 until TRACKED_DIMS) {
                val variance = (m2[i] / (sampleCount - 1).coerceAtLeast(1)).coerceAtLeast(MIN_VARIANCE[i])
                val z = (x[i] - mean[i]) / sqrt(variance)
                sumSq += z * z
            }
            sqrt(sumSq / TRACKED_DIMS).toFloat().coerceIn(0f, 12f)
        } else {
            0f
        }

        // Update online Welford baseline unless sample is a severe outlier after warmup
        val shouldUpdateBaseline = sampleCount < warmupSamples || zScore < OUTLIER_GATE_Z
        if (shouldUpdateBaseline && sampleCount < MAX_FROZEN_SAMPLES) {
            sampleCount++
            for (i in 0 until TRACKED_DIMS) {
                val delta = x[i] - mean[i]
                mean[i] += delta / sampleCount
                val delta2 = x[i] - mean[i]
                m2[i] += delta * delta2
            }
        }

        val progress = (sampleCount.toFloat() / warmupSamples.toFloat()).coerceIn(0f, 1f)
        val calibrated = sampleCount >= warmupSamples
        val anomalyScore = ((zScore / 5.0f) * 100f).roundToInt().coerceIn(0, 100)
        val isAnomaly = calibrated && zScore >= ANOMALY_Z_THRESHOLD

        // Compute instantaneous driving aggression from lateral/longitudinal G, yaw rate, & throttle
        val latG = abs(snapshot.sensors.linearAccel.x) / 9.80665f
        val lonG = abs(snapshot.sensors.linearAccel.y) / 9.80665f
        val combinedG = sqrt(latG * latG + lonG * lonG)
        val yawRate = abs(snapshot.sensors.gyro.z)
        val throttleBoost = if (snapshot.obd2.connected) {
            (snapshot.obd2.throttlePos / 100f).coerceIn(0f, 1f) * 0.35f
        } else {
            0f
        }
        val instantAggression = (combinedG * 1.45f + yawRate * 0.45f + throttleBoost).coerceIn(0f, 1.5f)
        emaAggression = if (!emaInitialized) {
            emaInitialized = true
            instantAggression
        } else {
            emaAggression * (1f - STYLE_ALPHA) + instantAggression * STYLE_ALPHA
        }

        val style = when {
            !calibrated && sampleCount < MIN_STYLE_SAMPLES -> DrivingStyleClass.CALIBRATING
            emaAggression < 0.22f -> DrivingStyleClass.ECO_SMOOTH
            emaAggression < 0.48f -> DrivingStyleClass.BALANCED
            emaAggression < 0.78f -> DrivingStyleClass.SPIRITED
            else -> DrivingStyleClass.AGGRESSIVE
        }

        return AnomalyEvaluation(
            anomalyScore = anomalyScore,
            zScore = max(0f, zScore),
            isAnomalyDetected = isAnomaly,
            drivingStyle = style,
            baselineProgress = progress,
            baselineSampleCount = sampleCount,
        )
    }

    @Synchronized
    fun reset() {
        sampleCount = 0
        mean.fill(0.0)
        m2.fill(0.0)
        emaAggression = 0f
        emaInitialized = false
    }

    companion object {
        const val DEFAULT_WARMUP_SAMPLES = 40
        private const val TRACKED_DIMS = 5
        private const val MIN_STATS_SAMPLES = 10
        private const val MIN_STYLE_SAMPLES = 12
        private const val MAX_FROZEN_SAMPLES = 2_000
        private const val OUTLIER_GATE_Z = 3.5f
        private const val ANOMALY_Z_THRESHOLD = 3.0f
        private const val STYLE_ALPHA = 0.12f

        // Variance floors prevent division-by-zero when phone sits stationary on a mount
        private val MIN_VARIANCE = doubleArrayOf(0.008, 0.012, 0.012, 0.008, 0.010)
    }
}
