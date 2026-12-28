package com.example

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates all local on-device ML inference on a single dedicated background thread so
 * LiteRT `CompiledModel` creation, warm-up, inference, and shutdown never block the UI thread.
 */
class OnDeviceMlManager(context: Context) {

    private val appContext = context.applicationContext
    private val mlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "RoadEye-LiteRT").apply { isDaemon = true }
    }
    private val mlDispatcher = mlExecutor.asCoroutineDispatcher()
    private val mlScope = CoroutineScope(SupervisorJob() + mlDispatcher)

    private val classifier = LiteRtSurfaceClassifier(appContext)
    private val anomalyDetector = OnlineDrivingAnomalyDetector()
    private val latencyTracker = MlLatencyTracker(capacity = 64)
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var isEnabled: Boolean = true

    @Volatile
    private var lastInferenceAtMs: Long = 0L

    @Volatile
    private var prevAccelMag: Float = 0f

    @Volatile
    private var prevAccelTimestampMs: Long = 0L

    @Volatile
    private var peakLinAccelSinceLastRun: Float = 0f

    @Volatile
    private var lastHazardReportAtMs: Long = 0L

    @Volatile
    var onHazardDetected: ((SurfaceMlLabel, Float, Int, TelemetrySnapshot, Long) -> Unit)? = null

    private var totalInferences: Long = 0L
    private var uncertainCount: Long = 0L

    private val _state = MutableStateFlow(OnDeviceMlState())
    val state: StateFlow<OnDeviceMlState> = _state.asStateFlow()

    fun setEnabled(enabled: Boolean) {
        if (isEnabled == enabled) return
        isEnabled = enabled
        if (!enabled) {
            _state.value = _state.value.copy(
                enabled = false,
                runtime = MlRuntimeKind.DISABLED,
            )
        } else {
            ensureInitializedAsync()
            _state.value = _state.value.copy(
                enabled = true,
                runtime = classifier.activeRuntime,
            )
        }
    }

    fun start() {
        if (isEnabled) {
            ensureInitializedAsync()
        }
    }

    private fun ensureInitializedAsync() {
        if (!initialized.compareAndSet(false, true)) return
        mlScope.launch {
            val runtime = classifier.initialize()
            _state.value = _state.value.copy(
                enabled = isEnabled,
                runtime = if (isEnabled) runtime else MlRuntimeKind.DISABLED,
                fallbackReason = classifier.fallbackReason,
            )
        }
    }

    fun onTelemetrySnapshot(snapshot: TelemetrySnapshot, nowMs: Long = System.currentTimeMillis()) {
        val lin = snapshot.sensors.linearAccel
        val linMag = sqrt(lin.x * lin.x + lin.y * lin.y + lin.z * lin.z)
        if (linMag > peakLinAccelSinceLastRun) {
            peakLinAccelSinceLastRun = linMag
        }
        val dtSec = if (prevAccelTimestampMs > 0L) {
            ((nowMs - prevAccelTimestampMs) / 1000f).coerceIn(0.02f, 2.0f)
        } else {
            0.05f
        }
        val jerk = if (prevAccelTimestampMs > 0L) {
            kotlin.math.abs(linMag - prevAccelMag) / dtSec
        } else {
            0f
        }
        prevAccelMag = linMag
        prevAccelTimestampMs = nowMs

        if (!isEnabled) return
        if (nowMs - lastInferenceAtMs < INFERENCE_INTERVAL_MS) return
        lastInferenceAtMs = nowMs
        val peakWindow = peakLinAccelSinceLastRun
        peakLinAccelSinceLastRun = 0f

        ensureInitializedAsync()
        mlScope.launch {
            if (!isEnabled) return@launch
            val runtime = classifier.initialize()
            val features = RoadEyeFeatureExtractor.extract(
                snapshot = snapshot,
                accelJerkMps3 = jerk,
                peakLinearAccelMps2 = peakWindow,
            )
            val t0 = SystemClock.elapsedRealtimeNanos()
            val probsRaw = classifier.infer(features.toFloatArray())
            val latencyMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            latencyTracker.record(latencyMs)
            val latencyStats = latencyTracker.snapshot()
            val probs = RoadEyeFeatureExtractor.toSurfaceProbabilities(probsRaw)
            val best = probs.maxByOrNull { it.probability }
                ?: SurfaceClassProbability(SurfaceMlLabel.SMOOTH, 1f)
            val margin = RoadEyeMlEvaluator.confidenceMargin(probs)
            val uncertain = RoadEyeMlEvaluator.isUncertainPrediction(best.probability, margin)
            if (uncertain) uncertainCount++
            val anomaly = anomalyDetector.evaluate(features, snapshot)
            totalInferences++
            val existingReport = _state.value.evaluationReport

            _state.value = OnDeviceMlState(
                enabled = true,
                runtime = runtime,
                modelName = LiteRtSurfaceClassifier.DEFAULT_MODEL_ASSET,
                predictedSurface = best.label,
                confidence = best.probability,
                probabilities = probs,
                anomalyScore = anomaly.anomalyScore,
                anomalyZScore = anomaly.zScore,
                isAnomalyDetected = anomaly.isAnomalyDetected,
                drivingStyle = anomaly.drivingStyle,
                baselineProgress = anomaly.baselineProgress,
                baselineSampleCount = anomaly.baselineSampleCount,
                inferenceLatencyMs = latencyMs,
                p50LatencyMs = latencyStats.p50Ms,
                p95LatencyMs = latencyStats.p95Ms,
                avgLatencyMs = latencyStats.avgMs,
                totalLatencySamples = latencyStats.sampleCount,
                confidenceMargin = margin,
                isUncertain = uncertain,
                uncertainCount = uncertainCount,
                totalInferences = totalInferences,
                fallbackReason = classifier.fallbackReason,
                evaluationReport = existingReport,
            )

            if (!uncertain && shouldAutoReportHazard(
                    predictedSurface = best.label,
                    confidence = best.probability,
                    isAnomalyDetected = anomaly.isAnomalyDetected,
                    anomalyScore = anomaly.anomalyScore,
                    lastReportAtMs = lastHazardReportAtMs,
                    nowMs = nowMs,
                )
            ) {
                lastHazardReportAtMs = nowMs
                onHazardDetected?.invoke(
                    best.label,
                    best.probability,
                    anomaly.anomalyScore,
                    snapshot,
                    nowMs,
                )
            }
        }
    }

    fun runSelfEvaluation() {
        ensureInitializedAsync()
        mlScope.launch {
            val runtime = classifier.initialize()
            val report = RoadEyeMlEvaluator.runSelfEvaluation(
                inferFn = { features -> classifier.infer(features) },
            )
            _state.value = _state.value.copy(
                runtime = if (isEnabled) runtime else MlRuntimeKind.DISABLED,
                fallbackReason = classifier.fallbackReason,
                evaluationReport = report,
            )
        }
    }

    fun resetBaseline() {
        anomalyDetector.reset()
        latencyTracker.reset()
        uncertainCount = 0L
        lastHazardReportAtMs = 0L
        _state.value = _state.value.copy(
            anomalyScore = 0,
            anomalyZScore = 0f,
            isAnomalyDetected = false,
            drivingStyle = DrivingStyleClass.CALIBRATING,
            baselineProgress = 0f,
            baselineSampleCount = 0,
            p50LatencyMs = 0f,
            p95LatencyMs = 0f,
            avgLatencyMs = 0f,
            totalLatencySamples = 0,
            uncertainCount = 0L,
        )
    }

    fun close() {
        mlScope.launch {
            classifier.close()
        }.invokeOnCompletion {
            mlScope.cancel()
            mlExecutor.shutdown()
        }
    }

    companion object {
        private const val INFERENCE_INTERVAL_MS = 450L
        const val ML_AUTO_REPORT_CONFIDENCE_MIN = 0.72f
        const val ML_AUTO_REPORT_ANOMALY_MIN = 85
        const val ML_AUTO_REPORT_COOLDOWN_MS = 20_000L

        fun shouldAutoReportHazard(
            predictedSurface: SurfaceMlLabel,
            confidence: Float,
            isAnomalyDetected: Boolean,
            anomalyScore: Int,
            lastReportAtMs: Long,
            nowMs: Long,
        ): Boolean {
            if (lastReportAtMs > 0L && (nowMs - lastReportAtMs) < ML_AUTO_REPORT_COOLDOWN_MS) {
                return false
            }
            val surfaceHazard = predictedSurface == SurfaceMlLabel.HAZARD_SPIKE &&
                confidence >= ML_AUTO_REPORT_CONFIDENCE_MIN
            val severeAnomaly = isAnomalyDetected && anomalyScore >= ML_AUTO_REPORT_ANOMALY_MIN
            return surfaceHazard || severeAnomaly
        }
    }
}
