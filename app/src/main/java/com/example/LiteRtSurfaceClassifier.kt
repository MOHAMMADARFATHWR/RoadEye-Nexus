package com.example

import android.content.Context
import android.opengl.EGL14
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File

/**
 * Local inference wrapper around the official **LiteRT 2.3.0 `CompiledModel` API** for
 * `app/src/main/assets/roadeye_surface_classifier.tflite`.
 *
 * Follows the recommended LiteRT lifecycle rules:
 * - Create, run, and close on the same dedicated single-thread background executor.
 * - Reuse `TensorBuffer` instances across calls and close them before `model.close()`.
 * - Stage the model asset atomically to `noBackupFilesDir` for memory-mapped loading.
 * - Use `Accelerator.CPU` (XNNPACK) by default for this compact 8→16→4 MLP so background
 *   threads never invoke OpenGL ES / GPU delegate probing without a current EGL context.
 * - If native `libLiteRt.so` is unavailable (e.g. host JVM Robolectric tests), transparently
 *   report `MlRuntimeKind.KOTLIN_FALLBACK` using the mirrored trained weights.
 */
class LiteRtSurfaceClassifier(
    context: Context,
    private val assetName: String = DEFAULT_MODEL_ASSET,
    private val modelVersion: String = MODEL_VERSION,
    private val preferGpu: Boolean = false,
) : AutoCloseable {

    private val appContext = context.applicationContext
    private var model: CompiledModel? = null
    private val inputs = mutableListOf<TensorBuffer>()
    private val outputs = mutableListOf<TensorBuffer>()

    var activeRuntime: MlRuntimeKind = MlRuntimeKind.INITIALIZING
        private set

    var fallbackReason: String? = null
        private set

    fun initialize(): MlRuntimeKind {
        if (model != null || activeRuntime == MlRuntimeKind.KOTLIN_FALLBACK) {
            return activeRuntime
        }
        val stagedModel = runCatching { stageModelAsset(appContext, assetName, modelVersion) }
            .getOrNull()
        val env = runCatching { sharedEnvironment }.getOrElse { error ->
            activeRuntime = MlRuntimeKind.KOTLIN_FALLBACK
            fallbackReason = error.javaClass.simpleName
            return activeRuntime
        }

        // 1. Default to LiteRT CPU (XNNPACK): faster for a 212-parameter MLP and avoids
        //    spawning OpenGL ES / GPU delegate threads with no current EGL context.
        if (tryLoad(env, stagedModel, Accelerator.CPU)) {
            activeRuntime = MlRuntimeKind.LITERT_CPU
            fallbackReason = null
            return activeRuntime
        }

        // 2. Only probe GPU when explicitly enabled and an EGL context is current on this thread.
        if (preferGpu && hasCurrentEglContext() && tryLoad(env, stagedModel, Accelerator.GPU)) {
            activeRuntime = MlRuntimeKind.LITERT_GPU
            fallbackReason = null
            return activeRuntime
        }

        // 3. Last-resort pure Kotlin FP32 engine (e.g., host JVM tests without native .so)
        activeRuntime = MlRuntimeKind.KOTLIN_FALLBACK
        return activeRuntime
    }

    private fun tryLoad(
        env: Environment,
        stagedModel: File?,
        accelerator: Accelerator,
    ): Boolean {
        return try {
            val options = if (accelerator == Accelerator.CPU) {
                CompiledModel.Options(accelerator).apply {
                    cpuOptions = CompiledModel.CpuOptions(numThreads = 2)
                }
            } else {
                CompiledModel.Options(accelerator)
            }
            val loaded = if (stagedModel != null && stagedModel.isFile) {
                CompiledModel.create(stagedModel.path, options, env)
            } else {
                CompiledModel.create(appContext.assets, assetName, options, env)
            }
            model = loaded
            inputs.clear()
            outputs.clear()
            inputs += loaded.createInputBuffers()
            outputs += loaded.createOutputBuffers()
            // Warm-up inference compiles GPU shaders / XNNPACK packs off the main thread
            inferInternal(FloatArray(MlFeatureVector.FEATURE_COUNT))
            true
        } catch (t: Throwable) {
            fallbackReason = t.message?.take(80) ?: t.javaClass.simpleName
            releaseNativeResources()
            false
        }
    }

    fun infer(features: FloatArray): FloatArray {
        require(features.size == MlFeatureVector.FEATURE_COUNT) {
            "Expected ${MlFeatureVector.FEATURE_COUNT} features, got ${features.size}"
        }
        return if (model != null && inputs.isNotEmpty() && outputs.isNotEmpty()) {
            try {
                inferInternal(features)
            } catch (t: Throwable) {
                fallbackReason = t.message?.take(80) ?: t.javaClass.simpleName
                releaseNativeResources()
                activeRuntime = MlRuntimeKind.KOTLIN_FALLBACK
                RoadEyeSurfaceModelWeights.inferFallback(features)
            }
        } else {
            RoadEyeSurfaceModelWeights.inferFallback(features)
        }
    }

    private fun inferInternal(features: FloatArray): FloatArray {
        val loaded = checkNotNull(model)
        inputs[0].writeFloat(features)
        loaded.run(inputs, outputs)
        return outputs[0].readFloat()
    }

    private fun releaseNativeResources() {
        runCatching { (inputs + outputs).forEach { it.close() } }
        inputs.clear()
        outputs.clear()
        runCatching { model?.close() }
        model = null
    }

    override fun close() {
        releaseNativeResources()
    }

    private fun hasCurrentEglContext(): Boolean = runCatching {
        EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT
    }.getOrDefault(false)

    companion object {
        const val DEFAULT_MODEL_ASSET = "roadeye_surface_classifier.tflite"
        const val MODEL_VERSION = "v1"

        private val sharedEnvironment: Environment by lazy { Environment.create() }

        private fun stageModelAsset(
            context: Context,
            assetName: String,
            version: String,
        ): File = File(context.noBackupFilesDir, "$version-$assetName").also { file ->
            if (!file.isFile) {
                context.noBackupFilesDir.listFiles()?.forEach {
                    if (it.name.endsWith("-$assetName")) it.delete()
                }
                val tmp = File("${file.path}.tmp")
                context.assets.open(assetName).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                check(tmp.renameTo(file))
            }
        }
    }
}
