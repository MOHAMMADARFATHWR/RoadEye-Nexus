package com.example

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.AmberTelemetry
import com.example.ui.theme.ChakraPetchFontFamily
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.launch

enum class StorySplashAct {
    OPEN_ROAD,
    CONVERGENCE,
    RADAR_PULSE,
    IRIS_ZOOM,
}

data class StorySplashFrame(
    val progress: Float,
    val act: StorySplashAct,
    val highwayProgress: Float,
    val highwayAlpha: Float,
    val dashPhase: Float,
    val eyeMorph: Float,
    val irisLock: Float,
    val reticleAlpha: Float,
    val radarRing1: Float,
    val radarRing2: Float,
    val sweepAngleDeg: Float,
    val nodeAlpha: Float,
    val brandAlpha: Float,
    val brandOffsetFraction: Float,
    val skipHintAlpha: Float,
    val irisRevealFraction: Float,
    val overlayAlpha: Float,
)

/**
 * Pure deterministic timeline math driving the 2.8-second RoadEye Nexus splash story:
 * Act I (0.00–0.30): Highway lanes streak inward toward a vanishing horizon.
 * Act II (0.30–0.56): Twin lanes bend into the RoadEye aperture & cyan iris locks in.
 * Act III (0.56–0.76): Dual concentric radar pulses illuminate 4 hazard nodes + wordmark.
 * Act IV (0.76–1.00): Eye iris zooms open radially revealing the live Cockpit/Auth screen.
 */
object StorySplashTimeline {
    const val DURATION_MS = 2800
    const val SKIP_FADE_MS = 140

    fun evaluate(rawProgress: Float): StorySplashFrame {
        val p = rawProgress.coerceIn(0f, 1f)
        val act = when {
            p < 0.30f -> StorySplashAct.OPEN_ROAD
            p < 0.56f -> StorySplashAct.CONVERGENCE
            p < 0.76f -> StorySplashAct.RADAR_PULSE
            else -> StorySplashAct.IRIS_ZOOM
        }

        val highwayProgress = smoothStep(0f, 0.36f, p)
        val highwayAlpha = (smoothStep(0f, 0.10f, p) * (1f - smoothStep(0.50f, 0.74f, p))).coerceIn(0f, 1f)
        val dashPhase = (p * 3.8f) % 1f

        val eyeMorph = smoothStep(0.24f, 0.56f, p)
        val irisLock = smoothStep(0.36f, 0.62f, p)
        val reticleAlpha = (smoothStep(0.30f, 0.48f, p) * (1f - smoothStep(0.78f, 0.90f, p))).coerceIn(0f, 1f)

        val radarRing1 = normalizedSegment(0.50f, 0.80f, p)
        val radarRing2 = normalizedSegment(0.58f, 0.88f, p)
        val sweepAngleDeg = -90f + (normalizedSegment(0.42f, 0.86f, p) * 360f)
        val nodeAlpha = (smoothStep(0.54f, 0.68f, p) * (1f - smoothStep(0.76f, 0.88f, p))).coerceIn(0f, 1f)

        val brandIn = smoothStep(0.46f, 0.64f, p)
        val brandOut = 1f - smoothStep(0.75f, 0.86f, p)
        val brandAlpha = (brandIn * brandOut).coerceIn(0f, 1f)
        val brandOffsetFraction = 1f - easeOutCubic(brandIn)

        val skipHintAlpha = (smoothStep(0.25f, 0.38f, p) * (1f - smoothStep(0.74f, 0.82f, p))).coerceIn(0f, 1f)

        val irisReveal = easeInOutCubic(normalizedSegment(0.74f, 1.0f, p))
        val overlayAlpha = (1f - smoothStep(0.92f, 1.0f, p)).coerceIn(0f, 1f)

        return StorySplashFrame(
            progress = p,
            act = act,
            highwayProgress = highwayProgress,
            highwayAlpha = highwayAlpha,
            dashPhase = dashPhase,
            eyeMorph = eyeMorph,
            irisLock = irisLock,
            reticleAlpha = reticleAlpha,
            radarRing1 = radarRing1,
            radarRing2 = radarRing2,
            sweepAngleDeg = sweepAngleDeg,
            nodeAlpha = nodeAlpha,
            brandAlpha = brandAlpha,
            brandOffsetFraction = brandOffsetFraction,
            skipHintAlpha = skipHintAlpha,
            irisRevealFraction = irisReveal,
            overlayAlpha = overlayAlpha,
        )
    }

    private fun normalizedSegment(start: Float, end: Float, value: Float): Float =
        ((value - start) / (end - start)).coerceIn(0f, 1f)

    private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        val t = normalizedSegment(edge0, edge1, x)
        return t * t * (3f - 2f * t)
    }

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    private fun easeInOutCubic(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return if (c < 0.5f) {
            4f * c * c * c
        } else {
            1f - ((-2f * c + 2f).let { it * it * it } / 2f)
        }
    }
}

/**
 * Process-level guard so rotation or theme toggles never replay the story splash mid-drive.
 */
object StorySplashSessionGate {
    @Volatile
    var hasPlayedInProcess: Boolean = false
}

fun isSystemReduceMotionEnabled(context: Context): Boolean = runCatching {
    val scale = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
    scale <= 0f
}.getOrDefault(false)

private val SplashBaseMatch = Color(0xFF0E1317)

@Composable
fun RoadEyeStorySplashOverlay(
    pureOledBlack: Boolean,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    skipImmediately: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val progressAnim = remember { Animatable(0f) }
    val skipFadeAnim = remember { Animatable(1f) }
    var isSkipping by remember { mutableStateOf(false) }

    val reduceMotion = remember(context) { isSystemReduceMotionEnabled(context) }

    LaunchedEffect(skipImmediately, reduceMotion) {
        if (skipImmediately || reduceMotion) {
            onFinished()
            return@LaunchedEffect
        }
        progressAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = StorySplashTimeline.DURATION_MS,
                easing = LinearEasing,
            ),
        )
        if (!isSkipping) {
            onFinished()
        }
    }

    if (skipImmediately || reduceMotion) return

    val frame = StorySplashTimeline.evaluate(progressAnim.value)
    val effectiveAlpha = (frame.overlayAlpha * skipFadeAnim.value).coerceIn(0f, 1f)
    val skipCd = stringResource(R.string.splash_skip_cd)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("story_splash_overlay")
            .semantics { contentDescription = skipCd }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (!isSkipping) {
                    isSkipping = true
                    scope.launch {
                        skipFadeAnim.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(StorySplashTimeline.SKIP_FADE_MS),
                        )
                        onFinished()
                    }
                }
            }
            .graphicsLayer {
                alpha = effectiveAlpha
            },
    ) {
        val baseColor = if (pureOledBlack) Color.Black else SplashBaseMatch
        val edgeColor = if (pureOledBlack) Color.Black else ObsidianVoid
        val availableWidth = maxWidth
        val availableHeight = maxHeight
        val minDimDp = if (availableWidth < availableHeight) availableWidth else availableHeight
        val brandTopPadding = (availableHeight * 0.44f + minDimDp * 0.21f)
            .coerceAtLeast(16.dp)
            .coerceAtMost((availableHeight - 116.dp).coerceAtLeast(16.dp))

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val minDim = min(w, h)
            val center = Offset(w / 2f, h * 0.44f)
            val maxDiagonal = sqrt(w * w + h * h)

            // Seamless backdrop matching native Android splash color
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(baseColor, edgeColor),
                    center = center,
                    radius = maxDiagonal * 0.65f,
                ),
            )

            // Act I: Perspective highway grid & converging lane dashes
            if (frame.highwayAlpha > 0.01f) {
                drawConvergingHighway(
                    center = center,
                    width = w,
                    height = h,
                    minDim = minDim,
                    progress = frame.highwayProgress,
                    dashPhase = frame.dashPhase,
                    alpha = frame.highwayAlpha,
                )
            }

            // Act II: Lanes bend into the almond-shaped RoadEye aperture + central iris
            if (frame.eyeMorph > 0.01f) {
                drawRoadEyeAperture(
                    center = center,
                    minDim = minDim,
                    eyeMorph = frame.eyeMorph,
                    irisLock = frame.irisLock,
                    reticleAlpha = frame.reticleAlpha,
                    sweepAngleDeg = frame.sweepAngleDeg,
                )
            }

            // Act III: Dual concentric hazard radar rings + 4 spatial road nodes
            drawRadarPulseAndNodes(
                center = center,
                minDim = minDim,
                ring1 = frame.radarRing1,
                ring2 = frame.radarRing2,
                nodeAlpha = frame.nodeAlpha,
                sweepAngleDeg = frame.sweepAngleDeg,
            )

            // Act IV: Expanding radial eye-iris cutout revealing live Cockpit/Auth screen beneath
            if (frame.irisRevealFraction > 0.005f) {
                val irisRadius = (minDim * 0.055f) + (maxDiagonal * 0.78f * frame.irisRevealFraction)
                // Bright leading aperture rim right around the cutout
                val rimAlpha = (1f - frame.irisRevealFraction).coerceIn(0f, 1f) * 0.85f
                if (rimAlpha > 0.02f) {
                    drawCircle(
                        color = ElectricCyan.copy(alpha = rimAlpha),
                        radius = irisRadius + 3.dp.toPx(),
                        center = center,
                        style = Stroke(width = 2.5.dp.toPx()),
                    )
                }
                drawCircle(
                    color = Color.Transparent,
                    radius = irisRadius,
                    center = center,
                    blendMode = BlendMode.Clear,
                )
            }
        }

        // Act III Brand Lockup anchored proportionally below the RoadEye iris
        if (frame.brandAlpha > 0.01f) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = brandTopPadding, start = 16.dp, end = 16.dp)
                    .offset {
                        IntOffset(0, (frame.brandOffsetFraction * 20.dp.toPx()).roundToInt())
                    }
                    .graphicsLayer { alpha = frame.brandAlpha },
            ) {
                Text(
                    text = stringResource(R.string.splash_brand_title),
                    fontFamily = ChakraPetchFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    letterSpacing = 4.sp,
                    color = TextPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("story_splash_title"),
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.splash_brand_tagline),
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    letterSpacing = 2.sp,
                    color = ElectricCyan.copy(alpha = 0.88f),
                    textAlign = TextAlign.Center,
                )
            }
        }

        // Discreet bottom safe-area Tap to skip hint
        if (frame.skipHintAlpha > 0.01f) {
            Text(
                text = stringResource(R.string.splash_skip_hint),
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp,
                letterSpacing = 1.4.sp,
                color = TextSecondary.copy(alpha = 0.72f * frame.skipHintAlpha),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(bottom = 24.dp)
                    .testTag("story_splash_skip_hint"),
            )
        }
    }
}

private fun DrawScope.drawConvergingHighway(
    center: Offset,
    width: Float,
    height: Float,
    minDim: Float,
    progress: Float,
    dashPhase: Float,
    alpha: Float,
) {
    val horizonY = center.y
    val bottomY = height * 1.02f
    val bottomHalfOuter = width * 0.48f
    val bottomHalfInner = width * 0.16f

    // Distant horizon line & subtle amber glow
    drawLine(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                ElectricCyan.copy(alpha = 0.35f * alpha),
                AmberTelemetry.copy(alpha = 0.45f * alpha),
                ElectricCyan.copy(alpha = 0.35f * alpha),
                Color.Transparent,
            ),
        ),
        start = Offset(0f, horizonY),
        end = Offset(width, horizonY),
        strokeWidth = 1.2.dp.toPx(),
    )

    // Subtle radial horizon beacon
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                ElectricCyan.copy(alpha = 0.28f * alpha * progress),
                Color.Transparent,
            ),
            center = center,
            radius = minDim * 0.24f,
        ),
        radius = minDim * 0.24f,
        center = center,
    )

    // Outer shoulder lanes & inner perspective rails converging to the eye center
    val leftOuterStart = Offset(center.x - bottomHalfOuter, bottomY)
    val rightOuterStart = Offset(center.x + bottomHalfOuter, bottomY)
    val leftInnerStart = Offset(center.x - bottomHalfInner, bottomY)
    val rightInnerStart = Offset(center.x + bottomHalfInner, bottomY)

    fun lerpPt(a: Offset, b: Offset, t: Float) =
        Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

    val outerStroke = 2.4.dp.toPx()
    val innerStroke = 1.3.dp.toPx()
    drawLine(
        color = ElectricCyan.copy(alpha = 0.72f * alpha),
        start = leftOuterStart,
        end = lerpPt(leftOuterStart, center, progress),
        strokeWidth = outerStroke,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = ElectricCyan.copy(alpha = 0.72f * alpha),
        start = rightOuterStart,
        end = lerpPt(rightOuterStart, center, progress),
        strokeWidth = outerStroke,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = SignalEmerald.copy(alpha = 0.35f * alpha),
        start = leftInnerStart,
        end = lerpPt(leftInnerStart, center, progress),
        strokeWidth = innerStroke,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = SignalEmerald.copy(alpha = 0.35f * alpha),
        start = rightInnerStart,
        end = lerpPt(rightInnerStart, center, progress),
        strokeWidth = innerStroke,
        cap = StrokeCap.Round,
    )

    // Moving perspective center dashes rushing toward the horizon eye
    val dashCount = 6
    for (i in 0 until dashCount) {
        val rawT = ((i.toFloat() / dashCount) + dashPhase) % 1f
        val easedT = rawT * rawT
        val tStart = easedT * progress
        val tEnd = (easedT + 0.08f).coerceAtMost(1f) * progress
        if (tEnd <= tStart + 0.005f) continue
        val y0 = bottomY + (horizonY - bottomY) * tStart
        val y1 = bottomY + (horizonY - bottomY) * tEnd
        val dashAlpha = (1f - rawT * 0.65f) * alpha * 0.85f
        val dashW = (2.8.dp.toPx() * (1f - rawT * 0.65f)).coerceAtLeast(1.dp.toPx())
        drawLine(
            color = TextPrimary.copy(alpha = dashAlpha),
            start = Offset(center.x, y0),
            end = Offset(center.x, y1),
            strokeWidth = dashW,
            cap = StrokeCap.Round,
        )
    }
}

private fun DrawScope.drawRoadEyeAperture(
    center: Offset,
    minDim: Float,
    eyeMorph: Float,
    irisLock: Float,
    reticleAlpha: Float,
    sweepAngleDeg: Float,
) {
    val eyeHalfW = minDim * (0.20f + 0.14f * eyeMorph)
    val eyeHalfH = minDim * (0.02f + 0.15f * eyeMorph)

    val eyePath = Path().apply {
        moveTo(center.x - eyeHalfW, center.y)
        cubicTo(
            center.x - eyeHalfW * 0.45f,
            center.y - eyeHalfH * 1.35f,
            center.x + eyeHalfW * 0.45f,
            center.y - eyeHalfH * 1.35f,
            center.x + eyeHalfW,
            center.y,
        )
        cubicTo(
            center.x + eyeHalfW * 0.45f,
            center.y + eyeHalfH * 1.35f,
            center.x - eyeHalfW * 0.45f,
            center.y + eyeHalfH * 1.35f,
            center.x - eyeHalfW,
            center.y,
        )
        close()
    }

    // Soft interior optical glow
    drawPath(
        path = eyePath,
        brush = Brush.radialGradient(
            colors = listOf(
                ElectricCyan.copy(alpha = 0.22f * eyeMorph),
                Color.Transparent,
            ),
            center = center,
            radius = eyeHalfW * 0.9f,
        ),
    )

    // Outer aperture rim
    drawPath(
        path = eyePath,
        color = ElectricCyan.copy(alpha = 0.92f * eyeMorph),
        style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
    )

    // Inner reticle ring & rotating azimuth tick
    val irisRadius = minDim * 0.105f * (0.55f + 0.45f * irisLock)
    if (irisLock > 0.01f) {
        drawCircle(
            color = SignalEmerald.copy(alpha = 0.55f * irisLock),
            radius = irisRadius * 1.24f,
            center = center,
            style = Stroke(width = 1.2.dp.toPx()),
        )
        drawCircle(
            color = ElectricCyan.copy(alpha = 0.95f * irisLock),
            radius = irisRadius,
            center = center,
            style = Stroke(width = 2.4.dp.toPx()),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    ElectricCyan.copy(alpha = 0.95f * irisLock),
                    SignalEmerald.copy(alpha = 0.55f * irisLock),
                    Color.Transparent,
                ),
                center = center,
                radius = irisRadius * 0.72f,
            ),
            radius = irisRadius * 0.72f,
            center = center,
        )
        // Bright pupil core
        drawCircle(
            color = TextPrimary.copy(alpha = irisLock),
            radius = minDim * 0.019f,
            center = center,
        )
    }

    if (reticleAlpha > 0.01f) {
        val tickInner = irisRadius * 1.28f
        val tickOuter = irisRadius * 1.56f
        val angles = floatArrayOf(0f, 90f, 180f, 270f)
        for (deg in angles) {
            val rad = deg * (PI / 180.0)
            drawLine(
                color = ElectricCyan.copy(alpha = 0.7f * reticleAlpha),
                start = Offset(
                    center.x + (cos(rad) * tickInner).toFloat(),
                    center.y + (sin(rad) * tickInner).toFloat(),
                ),
                end = Offset(
                    center.x + (cos(rad) * tickOuter).toFloat(),
                    center.y + (sin(rad) * tickOuter).toFloat(),
                ),
                strokeWidth = 1.4.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        // Subtle amber sweeping telemetry arc
        drawArc(
            color = AmberTelemetry.copy(alpha = 0.85f * reticleAlpha),
            startAngle = sweepAngleDeg,
            sweepAngle = 58f,
            useCenter = false,
            topLeft = Offset(center.x - irisRadius * 1.4f, center.y - irisRadius * 1.4f),
            size = Size(irisRadius * 2.8f, irisRadius * 2.8f),
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

private fun DrawScope.drawRadarPulseAndNodes(
    center: Offset,
    minDim: Float,
    ring1: Float,
    ring2: Float,
    nodeAlpha: Float,
    sweepAngleDeg: Float,
) {
    val maxRadarRadius = minDim * 0.46f

    if (ring1 in 0.01f..0.99f) {
        drawCircle(
            color = ElectricCyan.copy(alpha = (1f - ring1) * 0.72f),
            radius = minDim * 0.08f + maxRadarRadius * ring1,
            center = center,
            style = Stroke(width = 2.dp.toPx()),
        )
    }
    if (ring2 in 0.01f..0.99f) {
        drawCircle(
            color = SignalEmerald.copy(alpha = (1f - ring2) * 0.65f),
            radius = minDim * 0.06f + maxRadarRadius * 0.88f * ring2,
            center = center,
            style = Stroke(width = 1.6.dp.toPx()),
        )
    }

    if (nodeAlpha > 0.01f) {
        val nodeOrbit = minDim * 0.29f
        val nodeOffsetsDeg = floatArrayOf(-38f, 38f, 142f, 218f)
        for (idx in nodeOffsetsDeg.indices) {
            val rad = (nodeOffsetsDeg[idx] + (sweepAngleDeg * 0.04f)) * (PI / 180.0)
            val pt = Offset(
                center.x + (cos(rad) * nodeOrbit).toFloat(),
                center.y + (sin(rad) * nodeOrbit * 0.62f).toFloat(),
            )
            val color = if (idx % 2 == 0) SignalEmerald else ElectricCyan
            drawCircle(
                color = color.copy(alpha = 0.28f * nodeAlpha),
                radius = 7.dp.toPx(),
                center = pt,
            )
            drawRoundRect(
                color = color.copy(alpha = 0.95f * nodeAlpha),
                topLeft = Offset(pt.x - 2.5.dp.toPx(), pt.y - 2.5.dp.toPx()),
                size = Size(5.dp.toPx(), 5.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
        }
    }
}
