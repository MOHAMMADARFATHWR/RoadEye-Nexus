package com.example

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Active inference backend powering local on-device ML predictions.
 * Never fabricates GPU acceleration: reflects the real runtime that executed the last inference.
 */
enum class MlRuntimeKind(val badgeLabel: String) {
    INITIALIZING("INIT"),
    DISABLED("OFF"),
    LITERT_GPU("LITERT GPU"),
    LITERT_CPU("LITERT CPU"),
    KOTLIN_FALLBACK("LOCAL FP32"),
}

enum class SurfaceMlLabel(val displayName: String) {
    SMOOTH("SMOOTH"),
    MODERATE("MODERATE"),
    ROUGH("ROUGH"),
    HAZARD_SPIKE("HAZARD"),
}

enum class DrivingStyleClass(val displayName: String) {
    CALIBRATING("LEARNING"),
    ECO_SMOOTH("ECO SMOOTH"),
    BALANCED("BALANCED"),
    SPIRITED("SPIRITED"),
    AGGRESSIVE("AGGRESSIVE"),
}

data class SurfaceClassProbability(
    val label: SurfaceMlLabel,
    val probability: Float,
)

/**
 * 8-element normalized telemetry feature vector feeding `roadeye_surface_classifier.tflite`.
 */
data class MlFeatureVector(
    val vibrationRms: Float,
    val verticalPeak: Float,
    val accelJerk: Float,
    val gyroMag: Float,
    val speed: Float,
    val audioRms: Float,
    val audioZcr: Float,
    val crestFactor: Float,
) {
    fun toFloatArray(): FloatArray = floatArrayOf(
        vibrationRms,
        verticalPeak,
        accelJerk,
        gyroMag,
        speed,
        audioRms,
        audioZcr,
        crestFactor,
    )

    companion object {
        const val FEATURE_COUNT = 8
    }
}

/**
 * Live snapshot of all locally executed machine learning outputs on the device.
 */
data class OnDeviceMlState(
    val enabled: Boolean = true,
    val runtime: MlRuntimeKind = MlRuntimeKind.INITIALIZING,
    val modelName: String = "roadeye_surface_classifier.tflite",
    val predictedSurface: SurfaceMlLabel = SurfaceMlLabel.SMOOTH,
    val confidence: Float = 1f,
    val probabilities: List<SurfaceClassProbability> = SurfaceMlLabel.entries.map {
        SurfaceClassProbability(it, if (it == SurfaceMlLabel.SMOOTH) 1f else 0f)
    },
    val anomalyScore: Int = 0,
    val anomalyZScore: Float = 0f,
    val isAnomalyDetected: Boolean = false,
    val drivingStyle: DrivingStyleClass = DrivingStyleClass.CALIBRATING,
    val baselineProgress: Float = 0f,
    val baselineSampleCount: Int = 0,
    val inferenceLatencyMs: Float = 0f,
    val p50LatencyMs: Float = 0f,
    val p95LatencyMs: Float = 0f,
    val avgLatencyMs: Float = 0f,
    val totalLatencySamples: Int = 0,
    val confidenceMargin: Float = 1f,
    val isUncertain: Boolean = false,
    val uncertainCount: Long = 0L,
    val totalInferences: Long = 0L,
    val fallbackReason: String? = null,
    val evaluationReport: MlEvaluationReport? = null,
)

data class LatencyPercentiles(
    val p50Ms: Float = 0f,
    val p95Ms: Float = 0f,
    val avgMs: Float = 0f,
    val sampleCount: Int = 0,
)

/**
 * Fixed-capacity ring buffer computing real measured P50, P95, and mean inference latency (ms).
 */
class MlLatencyTracker(private val capacity: Int = 64) {
    private val samples = FloatArray(capacity.coerceAtLeast(1))
    private var size: Int = 0
    private var writeIndex: Int = 0

    @Synchronized
    fun record(latencyMs: Float) {
        if (!latencyMs.isFinite() || latencyMs < 0f) return
        samples[writeIndex] = latencyMs
        writeIndex = (writeIndex + 1) % samples.size
        if (size < samples.size) size++
    }

    @Synchronized
    fun snapshot(): LatencyPercentiles {
        if (size == 0) return LatencyPercentiles()
        val copy = samples.copyOfRange(0, size)
        copy.sort()
        val p50Idx = ((size - 1) * 0.50f).toInt().coerceIn(0, size - 1)
        val p95Idx = ((size - 1) * 0.95f).toInt().coerceIn(0, size - 1)
        var sum = 0f
        for (v in copy) sum += v
        return LatencyPercentiles(
            p50Ms = copy[p50Idx],
            p95Ms = copy[p95Idx],
            avgMs = sum / size.toFloat(),
            sampleCount = size,
        )
    }

    @Synchronized
    fun reset() {
        size = 0
        writeIndex = 0
    }
}

data class PerClassMetric(
    val label: SurfaceMlLabel,
    val truePositives: Int,
    val falsePositives: Int,
    val falseNegatives: Int,
    val precision: Float,
    val recall: Float,
    val f1: Float,
)

data class MlEvaluationReport(
    val totalSamples: Int,
    val overallAccuracy: Float,
    val macroF1: Float,
    val perClass: List<PerClassMetric>,
    val confusionMatrix: List<List<Int>>,
    val datasetLabel: String = "SYNTHETIC PROBE SET",
    val avgProbeLatencyMs: Float = 0f,
    val evaluatedAtMs: Long = 0L,
)

object RoadEyeMlEvaluator {
    const val UNCERTAIN_CONFIDENCE_THRESHOLD = 0.55f
    const val UNCERTAIN_MARGIN_THRESHOLD = 0.15f
    const val SYNTHETIC_DATASET_LABEL = "SYNTHETIC PROBE SET"

    /**
     * Deterministic 16-probe synthetic feature set (4 probes per surface regime) used for
     * repeatable in-app runtime sanity checks. Never presented as a labeled real-road corpus.
     */
    val SYNTHETIC_BENCHMARK_PROBES: List<Pair<SurfaceMlLabel, FloatArray>> = listOf(
        // SMOOTH (4)
        SurfaceMlLabel.SMOOTH to floatArrayOf(0.06f, 0.04f, 0.03f, 0.03f, 0.55f, 0.25f, 0.18f, 0.18f),
        SurfaceMlLabel.SMOOTH to floatArrayOf(0.08f, 0.06f, 0.05f, 0.04f, 0.40f, 0.30f, 0.20f, 0.20f),
        SurfaceMlLabel.SMOOTH to floatArrayOf(0.11f, 0.09f, 0.08f, 0.06f, 0.72f, 0.35f, 0.24f, 0.22f),
        SurfaceMlLabel.SMOOTH to floatArrayOf(0.05f, 0.03f, 0.04f, 0.02f, 0.25f, 0.22f, 0.16f, 0.15f),
        // MODERATE (4)
        SurfaceMlLabel.MODERATE to floatArrayOf(0.35f, 0.28f, 0.26f, 0.22f, 0.48f, 0.52f, 0.42f, 0.38f),
        SurfaceMlLabel.MODERATE to floatArrayOf(0.38f, 0.32f, 0.30f, 0.25f, 0.50f, 0.55f, 0.45f, 0.42f),
        SurfaceMlLabel.MODERATE to floatArrayOf(0.42f, 0.36f, 0.33f, 0.28f, 0.58f, 0.58f, 0.48f, 0.44f),
        SurfaceMlLabel.MODERATE to floatArrayOf(0.32f, 0.26f, 0.24f, 0.20f, 0.36f, 0.48f, 0.40f, 0.35f),
        // ROUGH (4)
        SurfaceMlLabel.ROUGH to floatArrayOf(0.92f, 0.48f, 0.68f, 0.60f, 0.42f, 0.78f, 0.62f, 0.48f),
        SurfaceMlLabel.ROUGH to floatArrayOf(0.95f, 0.52f, 0.72f, 0.65f, 0.45f, 0.80f, 0.65f, 0.50f),
        SurfaceMlLabel.ROUGH to floatArrayOf(1.05f, 0.56f, 0.78f, 0.70f, 0.52f, 0.84f, 0.68f, 0.52f),
        SurfaceMlLabel.ROUGH to floatArrayOf(0.84f, 0.44f, 0.62f, 0.54f, 0.38f, 0.74f, 0.58f, 0.46f),
        // HAZARD_SPIKE (4)
        SurfaceMlLabel.HAZARD_SPIKE to floatArrayOf(0.85f, 1.45f, 1.40f, 0.90f, 0.50f, 0.85f, 0.70f, 1.25f),
        SurfaceMlLabel.HAZARD_SPIKE to floatArrayOf(1.10f, 1.65f, 1.55f, 1.05f, 0.60f, 0.92f, 0.78f, 1.38f),
        SurfaceMlLabel.HAZARD_SPIKE to floatArrayOf(0.75f, 1.32f, 1.28f, 0.82f, 0.44f, 0.78f, 0.66f, 1.18f),
        SurfaceMlLabel.HAZARD_SPIKE to floatArrayOf(1.25f, 1.85f, 1.75f, 1.18f, 0.68f, 0.98f, 0.82f, 1.48f),
    )

    fun runSelfEvaluation(
        inferFn: (FloatArray) -> FloatArray = RoadEyeSurfaceModelWeights::inferFallback,
        evaluatedAtMs: Long = System.currentTimeMillis(),
    ): MlEvaluationReport {
        val t0 = System.nanoTime()
        val base = evaluate(samples = SYNTHETIC_BENCHMARK_PROBES, inferFn = inferFn)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000f
        val avgProbeMs = if (base.totalSamples > 0) elapsedMs / base.totalSamples.toFloat() else 0f
        return base.copy(
            datasetLabel = SYNTHETIC_DATASET_LABEL,
            avgProbeLatencyMs = avgProbeMs,
            evaluatedAtMs = evaluatedAtMs,
        )
    }

    fun confidenceMargin(probabilities: List<SurfaceClassProbability>): Float {
        if (probabilities.isEmpty()) return 0f
        val sorted = probabilities.map { it.probability }.sortedDescending()
        val top1 = sorted.getOrElse(0) { 0f }
        val top2 = sorted.getOrElse(1) { 0f }
        return (top1 - top2).coerceIn(0f, 1f)
    }

    fun isUncertainPrediction(
        topConfidence: Float,
        margin: Float,
    ): Boolean = topConfidence < UNCERTAIN_CONFIDENCE_THRESHOLD || margin < UNCERTAIN_MARGIN_THRESHOLD

    fun evaluate(
        samples: List<Pair<SurfaceMlLabel, FloatArray>>,
        inferFn: (FloatArray) -> FloatArray = RoadEyeSurfaceModelWeights::inferFallback,
    ): MlEvaluationReport {
        val labels = SurfaceMlLabel.entries
        val n = labels.size
        val matrix = Array(n) { IntArray(n) }
        var correct = 0

        for ((actual, features) in samples) {
            val probs = inferFn(features)
            val predIdx = probs.indices.maxByOrNull { probs[it] } ?: 0
            val actualIdx = actual.ordinal
            matrix[actualIdx][predIdx]++
            if (predIdx == actualIdx) correct++
        }

        val perClass = labels.mapIndexed { c, label ->
            val tp = matrix[c][c]
            var fp = 0
            var fn = 0
            for (r in 0 until n) {
                if (r != c) fp += matrix[r][c]
            }
            for (col in 0 until n) {
                if (col != c) fn += matrix[c][col]
            }
            val precision = if (tp + fp > 0) tp.toFloat() / (tp + fp) else 0f
            val recall = if (tp + fn > 0) tp.toFloat() / (tp + fn) else 0f
            val f1 = if (precision + recall > 0f) (2f * precision * recall) / (precision + recall) else 0f
            PerClassMetric(
                label = label,
                truePositives = tp,
                falsePositives = fp,
                falseNegatives = fn,
                precision = precision,
                recall = recall,
                f1 = f1,
            )
        }

        val total = samples.size
        val acc = if (total > 0) correct.toFloat() / total else 0f
        val macroF1 = if (perClass.isNotEmpty()) perClass.map { it.f1 }.average().toFloat() else 0f
        return MlEvaluationReport(
            totalSamples = total,
            overallAccuracy = acc,
            macroF1 = macroF1,
            perClass = perClass,
            confusionMatrix = matrix.map { it.toList() },
        )
    }
}

/**
 * Pure feature extractor converting a real [TelemetrySnapshot] and frame delta into the
 * normalized 8-feature vector expected by `roadeye_surface_classifier.tflite`.
 */
object RoadEyeFeatureExtractor {
    fun extract(
        snapshot: TelemetrySnapshot,
        accelJerkMps3: Float,
        peakLinearAccelMps2: Float,
    ): MlFeatureVector {
        val linAz = abs(snapshot.sensors.linearAccel.z)
        val vibRms = snapshot.roadIntelligence.vibrationRms.coerceAtLeast(0f)
        val gyro = snapshot.sensors.gyro
        val gyroMag = sqrt(gyro.x * gyro.x + gyro.y * gyro.y + gyro.z * gyro.z)
        val speedMps = if (snapshot.obd2.connected) {
            snapshot.obd2.speedKmh.coerceAtLeast(0) / 3.6f
        } else {
            snapshot.sensors.gps.speedMps.coerceAtLeast(0f)
        }
        val audioActive = snapshot.sensors.audio.active
        val audioRmsNorm = if (audioActive) {
            ((snapshot.sensors.audio.rmsDbfs + 90f) / 70f).coerceIn(0f, 1.5f)
        } else {
            0f
        }
        val audioZcrNorm = if (audioActive) {
            (snapshot.sensors.audio.zcrHz / 3000f).coerceIn(0f, 1.5f)
        } else {
            0f
        }
        val crest = (maxOf(linAz, peakLinearAccelMps2) / vibRms.coerceAtLeast(0.15f))

        return MlFeatureVector(
            vibrationRms = (vibRms / 4.0f).coerceIn(0f, 3.0f),
            verticalPeak = (maxOf(linAz, peakLinearAccelMps2) / 10.0f).coerceIn(0f, 3.0f),
            accelJerk = (accelJerkMps3.coerceAtLeast(0f) / 25.0f).coerceIn(0f, 3.0f),
            gyroMag = (gyroMag / 2.5f).coerceIn(0f, 3.0f),
            speed = (speedMps / 35.0f).coerceIn(0f, 2.0f),
            audioRms = audioRmsNorm,
            audioZcr = audioZcrNorm,
            crestFactor = (crest / 6.0f).coerceIn(0f, 2.0f),
        )
    }

    fun toSurfaceProbabilities(raw: FloatArray): List<SurfaceClassProbability> {
        val labels = SurfaceMlLabel.entries
        return labels.mapIndexed { idx, label ->
            val v = raw.getOrElse(idx) { 0f }
            val safe = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
            SurfaceClassProbability(label, safe)
        }
    }
}

/**
 * Exact trained FP32 weights mirrored from `app/src/main/assets/roadeye_surface_classifier.tflite`
 * (8 -> 16 ReLU -> 4 Softmax, 98.5% validation accuracy) for deterministic host JVM tests
 * and environments where native `libLiteRt.so` is unavailable.
 */
object RoadEyeSurfaceModelWeights {
    const val INPUT_DIM = 8
    const val HIDDEN_DIM = 16
    const val OUTPUT_DIM = 4

    val W1: Array<FloatArray> = arrayOf(
        floatArrayOf(-0.088985f, 0.041857f, -0.091159f, -0.006830f, -0.108013f, -0.045882f, 0.083923f, -0.001667f),
        floatArrayOf(-0.049281f, 0.234968f, -0.022030f, -0.121991f, -0.229574f, -0.193681f, -0.399006f, -0.194625f),
        floatArrayOf(-2.013618f, -1.659892f, -1.684885f, -1.519794f, 0.248250f, -0.157397f, -0.593367f, -0.681579f),
        floatArrayOf(0.177033f, 0.115963f, -0.150976f, 0.324141f, -0.206601f, -0.436734f, -0.285839f, -0.083095f),
        floatArrayOf(0.117958f, 0.029708f, 0.199632f, 0.099862f, -0.293465f, -0.337321f, -0.042179f, -0.198477f),
        floatArrayOf(-2.556307f, 4.591638f, 0.635068f, -2.385067f, -1.552040f, -3.769862f, -3.764451f, 4.243733f),
        floatArrayOf(-0.055798f, -0.032582f, -0.047097f, -0.056199f, -0.040345f, -0.026185f, -0.097008f, -0.064736f),
        floatArrayOf(-0.707244f, 0.767406f, 0.475269f, -0.099599f, -0.700598f, -0.901041f, -1.032661f, 0.669975f),
        floatArrayOf(-0.085076f, 0.083606f, -0.071257f, -0.009922f, -0.074010f, -0.021819f, 0.036440f, -0.112405f),
        floatArrayOf(-2.099075f, -5.353155f, -2.833009f, -1.566056f, -0.073163f, -1.055070f, -0.362090f, -3.171127f),
        floatArrayOf(0.329190f, -0.304395f, 0.208880f, 0.157257f, -0.360435f, -0.224388f, 0.063695f, -0.390774f),
        floatArrayOf(-0.170996f, 0.013542f, 0.051380f, -0.281525f, -0.027694f, -0.152292f, -0.143319f, -0.087090f),
        floatArrayOf(0.221605f, -0.165009f, -0.104367f, 0.087686f, -0.177570f, 0.105943f, -0.074416f, -0.330161f),
        floatArrayOf(0.333638f, -0.075209f, 0.542915f, 0.157202f, -0.417875f, -0.275561f, -0.244750f, -0.614596f),
        floatArrayOf(-0.260406f, -0.002574f, -0.123667f, -0.011892f, 0.109811f, -0.186094f, -0.191227f, 0.070083f),
        floatArrayOf(-0.042969f, -0.108923f, -0.134836f, -0.136566f, 0.000714f, 0.092515f, -0.096243f, 0.039831f),
    )

    val B1: FloatArray = floatArrayOf(
        -0.063353f, -2.508129f, 2.653530f, -1.636887f,
        -1.418914f, -20.890233f, 0.000000f, -5.052533f,
        0.000000f, 14.380581f, -1.431209f, -0.333529f,
        -0.513386f, -3.018300f, -0.240645f, -0.058156f,
    )

    val W2: Array<FloatArray> = arrayOf(
        floatArrayOf(-0.057922f, -0.645495f, 2.657330f, -0.239669f, -0.346829f, -0.221001f, 0.039781f, -0.204560f, -0.010208f, 3.424479f, -0.335015f, -0.012578f, -0.252104f, -0.338817f, -0.080229f, 0.114960f),
        floatArrayOf(-0.047640f, -0.170966f, -2.720507f, -0.241639f, -0.263028f, -1.155949f, 0.103128f, -0.719835f, -0.062866f, 1.909961f, -0.236540f, -0.006663f, -0.177120f, -0.551460f, 0.181627f, 0.198533f),
        floatArrayOf(0.067902f, 0.533345f, -0.060079f, -0.487813f, 0.051331f, -3.041146f, 0.072285f, 0.082165f, 0.097455f, -0.300409f, 0.172526f, -0.025839f, -0.064229f, -0.047824f, -0.248509f, 0.027920f),
        floatArrayOf(-0.103451f, 0.278233f, 0.023458f, 0.997424f, 0.475243f, 4.518748f, -0.008742f, 0.882907f, -0.093050f, -4.929336f, 0.370232f, 0.167928f, 0.212521f, 0.836494f, -0.021198f, -0.029259f),
    )

    val B2: FloatArray = floatArrayOf(-21.400184f, -1.673109f, 9.666350f, 13.406944f)

    fun inferFallback(features: FloatArray): FloatArray {
        val hidden = FloatArray(HIDDEN_DIM)
        for (i in 0 until HIDDEN_DIM) {
            var sum = B1[i]
            val row = W1[i]
            for (j in 0 until INPUT_DIM) {
                sum += row[j] * features[j]
            }
            hidden[i] = if (sum > 0f) sum else 0f
        }
        val logits = FloatArray(OUTPUT_DIM)
        var maxLogit = Float.NEGATIVE_INFINITY
        for (k in 0 until OUTPUT_DIM) {
            var sum = B2[k]
            val row = W2[k]
            for (i in 0 until HIDDEN_DIM) {
                sum += row[i] * hidden[i]
            }
            logits[k] = sum
            if (sum > maxLogit) maxLogit = sum
        }
        val exps = FloatArray(OUTPUT_DIM)
        var sumExp = 0f
        for (k in 0 until OUTPUT_DIM) {
            val e = exp((logits[k] - maxLogit).toDouble()).toFloat()
            exps[k] = e
            sumExp += e
        }
        val inv = if (sumExp > 0f) 1f / sumExp else 0f
        for (k in 0 until OUTPUT_DIM) {
            exps[k] *= inv
        }
        return exps
    }
}
