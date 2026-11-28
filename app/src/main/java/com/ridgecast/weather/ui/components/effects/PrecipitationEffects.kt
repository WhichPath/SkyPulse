package com.ridgecast.weather.ui.components.effects

import com.ridgecast.weather.ui.components.glass.*

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.ridgecast.weather.util.WeatherFamily
import com.ridgecast.weather.util.classifyWeather
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random

@Composable
internal fun RainEffect(
    modifier: Modifier,
    intensity: WeatherIntensity = WeatherIntensity(),
    windSlant: Float = 0f,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()

        // 根据强度动态调整粒子数量（4层）
        val farCount = (30 * intensity.particleCount).toInt().coerceIn(10, 60)
        val midFarCount = (35 * intensity.particleCount).toInt().coerceIn(15, 70)
        val midNearCount = (30 * intensity.particleCount).toInt().coerceIn(10, 60)
        val nearCount = (25 * intensity.particleCount).toInt().coerceIn(10, 50)

        // 4层雨滴数据
        val raindropsFar = remember(areaWidth, areaHeight, intensity.particleCount) { generateRainLayer(farCount, areaWidth, areaHeight, isFar = true) }
        val raindropsMidFar = remember(areaWidth, areaHeight, intensity.particleCount) { generateRainLayer(midFarCount, areaWidth, areaHeight, isFar = false) }
        val raindropsMidNear = remember(areaWidth, areaHeight, intensity.particleCount) { generateRainLayer(midNearCount, areaWidth, areaHeight, isFar = false) }
        val raindropsNear = remember(areaWidth, areaHeight, intensity.particleCount) { generateRainLayer(nearCount, areaWidth, areaHeight, isFar = false) }
        val rainMist = remember(areaWidth) { generateRainMist(areaWidth) }

        var animationTime by remember { mutableStateOf(0f) }
        var lastFrameTime by remember { mutableStateOf(0L) }

        LaunchedEffect(animationsEnabled, frameRateLimiter) {
            if (!animationsEnabled) return@LaunchedEffect
            // 恢复可见时重置，避免时间差导致粒子瞬移
            lastFrameTime = 0L
            while (isActive) {
                withFrameMillis { frameTime ->
                    if (frameRateLimiter.shouldRender(frameTime)) {
                        if (lastFrameTime > 0) {
                            val delta = (frameTime - lastFrameTime) / 1000f
                            animationTime += delta
                        }
                        lastFrameTime = frameTime
                    }
                }
            }
        }

        // 风横向速度（px/s，满强度 220）
        val windVx = windSlant * 220f

        Canvas(modifier = Modifier.fillMaxSize()) {
            val speedMultiplier = intensity.speed
            val alphaMultiplier = intensity.alpha
            val thicknessMultiplier = intensity.thickness

            // ============ 1. 远景层（far）- 小、淡、慢 ============
            raindropsFar.forEach { drop ->
                val speedFactor = 80f * speedMultiplier
                val vx = drop.speedX * 15 + windVx
                val vy = drop.speedY * speedFactor
                val x = wrap(drop.x + animationTime * vx, size.width + 60f) - 30f
                val y = wrap(drop.y + animationTime * vy, size.height + drop.length) - drop.length
                val angle = if (windVx != 0f) slantAngle(vx, vy) else 0f

                drawRainStreak(
                    x = x, y = y, length = drop.length,
                    width = drop.thickness * thicknessMultiplier * 0.4f,
                    alpha = drop.alpha * alphaMultiplier * 0.3f,
                    angle = angle, hard = false
                )
            }

            // ============ 2. 中远景层（mid-far） ============
            raindropsMidFar.forEach { drop ->
                val speedFactor = 120f * speedMultiplier
                val vx = drop.speedX * 25 + windVx
                val vy = drop.speedY * speedFactor
                val x = wrap(drop.x + animationTime * vx, size.width + 80f) - 40f
                val y = wrap(drop.y + animationTime * vy, size.height + drop.length) - drop.length
                val angle = if (windVx != 0f) slantAngle(vx, vy) else 0f

                drawRainStreak(
                    x = x, y = y, length = drop.length,
                    width = drop.thickness * thicknessMultiplier * 0.6f,
                    alpha = drop.alpha * alphaMultiplier * 0.5f,
                    angle = angle, hard = false
                )
            }

            // ============ 3. 中近景层（mid-near） ============
            raindropsMidNear.forEach { drop ->
                val speedFactor = 170f * speedMultiplier
                val vx = drop.speedX * 35 + windVx
                val vy = drop.speedY * speedFactor
                val x = wrap(drop.x + animationTime * vx, size.width + 100f) - 50f
                val y = wrap(drop.y + animationTime * vy, size.height + drop.length) - drop.length
                val angle = if (windVx != 0f) slantAngle(vx, vy) else 0f

                drawRainStreak(
                    x = x, y = y, length = drop.length,
                    width = drop.thickness * thicknessMultiplier * 0.8f,
                    alpha = drop.alpha * alphaMultiplier * 0.7f,
                    angle = angle, hard = false
                )

                // 雨滴头部高光（跟随倾斜后的落点）
                drawCircle(
                    color = Color.White.copy(alpha = drop.alpha * alphaMultiplier * 0.5f),
                    radius = drop.thickness * thicknessMultiplier * 0.5f,
                    center = Offset(x + sin(angle) * drop.length, y + cos(angle) * drop.length)
                )
            }

            // ============ 4. 近景层（near）- 最大、最明显、最快 ============
            raindropsNear.forEach { drop ->
                val speedFactor = 230f * speedMultiplier
                val vx = drop.speedX * 45 + windVx
                val vy = drop.speedY * speedFactor
                val x = wrap(drop.x + animationTime * vx, size.width + 120f) - 60f
                val y = wrap(drop.y + animationTime * vy, size.height + drop.length) - drop.length
                val angle = if (windVx != 0f) slantAngle(vx, vy) else 0f

                // 雨滴主体
                drawRainStreak(
                    x = x, y = y, length = drop.length,
                    width = drop.thickness * thicknessMultiplier,
                    alpha = drop.alpha * alphaMultiplier,
                    angle = angle, hard = true
                )

                // 雨滴头部高光（更明显）
                drawCircle(
                    color = Color.White.copy(alpha = drop.alpha * alphaMultiplier * 0.8f),
                    radius = drop.thickness * thicknessMultiplier * 0.8f,
                    center = Offset(x + sin(angle) * drop.length, y + cos(angle) * drop.length)
                )
            }

            // ============ 5. 底部水雾效果（暴雨时更明显，精灵化） ============
            val mistAlphaBoost = if (intensity.particleCount > 1.5f) 1.5f else 1f
            rainMist.forEach { mist ->
                val x = wrap(mist.x + animationTime * mist.speedX * 15, size.width + mist.size * 2) - mist.size
                val y = size.height - mist.y - mist.size * 0.3f

                drawGlow(
                    sprite = ParticleSprites.glowMist,
                    centerX = x, centerY = y,
                    radius = mist.size,
                    alpha = mist.alpha * mistAlphaBoost * 0.6f
                )
            }
        }
    }
}

/**
 * 生成单层雨滴数据
 * @param count 粒子数量
 * @param isFar 是否为远景层（更小、更淡）
 */
@Composable
internal fun SnowEffect(
    modifier: Modifier,
    intensity: WeatherIntensity = WeatherIntensity(),
    windSlant: Float = 0f,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()

        // 根据强度动态调整粒子数量
        val snowCount = (50 * intensity.particleCount).toInt().coerceIn(20, 120)
        val snowflakes = remember(areaWidth, areaHeight, intensity.particleCount) { generateSnowflakes(snowCount, areaWidth, areaHeight) }
        var animationTime by remember { mutableStateOf(0f) }
        var lastFrameTime by remember { mutableStateOf(0L) }

        LaunchedEffect(animationsEnabled, frameRateLimiter) {
            if (!animationsEnabled) return@LaunchedEffect
            lastFrameTime = 0L
            while (isActive) {
                withFrameMillis { frameTime ->
                    if (frameRateLimiter.shouldRender(frameTime)) {
                        if (lastFrameTime > 0) {
                            val delta = (frameTime - lastFrameTime) / 1000f
                            animationTime += delta
                        }
                        lastFrameTime = frameTime
                    }
                }
            }
        }

        // 雪花受风影响较弱（横向漂移系数 0.25）
        val windDrift = windSlant * 220f * 0.25f

        Canvas(modifier = Modifier.fillMaxSize()) {
            // 优化: 根据强度调整参数
            val speedMultiplier = intensity.speed
            val sizeMultiplier = intensity.size
            val alphaMultiplier = intensity.alpha

            snowflakes.forEach { flake ->
                // 摇摆效果
                val wobble = sin(animationTime * flake.wobbleSpeed + flake.wobbleOffset)
                val rawX = flake.x + wobble * flake.wobbleAmplitude + animationTime * windDrift
                val x = if (windDrift != 0f) {
                    wrap(rawX, size.width + flake.size * 4f) - flake.size * 2f
                } else {
                    rawX
                }
                val y = ((flake.y + animationTime * flake.speedY * speedMultiplier * 30) % (size.height + flake.size * 4)) - flake.size * 2

                val adjustedSize = flake.size * sizeMultiplier
                val adjustedAlpha = flake.alpha * alphaMultiplier

                // 外层光晕（精灵化）
                drawGlow(
                    sprite = ParticleSprites.glowSoft,
                    centerX = x, centerY = y,
                    radius = adjustedSize * 2.5f,
                    alpha = adjustedAlpha * 0.4f
                )

                // 内层实心
                drawCircle(
                    color = Color.White.copy(alpha = adjustedAlpha),
                    radius = adjustedSize * 0.6f,
                    center = Offset(x, y)
                )
            }
        }
    }
}

/**
 * 多云效果 - 远近云层视差漂浮
 * 支持风驱动方向/速度（无风数据时与原实现完全一致）
 */
@Composable
internal fun ThunderShowerEffect(
    modifier: Modifier,
    intensity: WeatherIntensity = WeatherIntensity(),
    windSlant: Float = 0f,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()

        // 根据强度动态调整粒子数量
        val rainCount = (100 * intensity.particleCount).toInt().coerceIn(50, 200)
        val raindrops = remember(areaWidth, areaHeight, intensity.particleCount) { generateRaindrops(rainCount, areaWidth, areaHeight) }
        val bolts = remember { List(3) { generateLightningBolt() } }
        var animationTime by remember { mutableStateOf(0f) }
        var lastFrameTime by remember { mutableStateOf(0L) }
        var lightningTime by remember { mutableStateOf(-1f) }
        var nextLightningTime by remember { mutableStateOf(Random.nextFloat() * 5f + 3f) }
        var boltIndex by remember { mutableStateOf(0) }

        LaunchedEffect(animationsEnabled, frameRateLimiter) {
            if (!animationsEnabled) return@LaunchedEffect
            lastFrameTime = 0L
            while (isActive) {
                withFrameMillis { frameTime ->
                    if (frameRateLimiter.shouldRender(frameTime)) {
                        if (lastFrameTime > 0) {
                            val delta = (frameTime - lastFrameTime) / 1000f
                            animationTime += delta

                            // 闪电触发
                            if (animationTime >= nextLightningTime) {
                                lightningTime = 0f
                                boltIndex = Random.nextInt(bolts.size)
                                nextLightningTime = animationTime + Random.nextFloat() * 6f + 4f
                            }
                            // 闪电序列推进
                            if (lightningTime >= 0f) {
                                lightningTime += delta
                                if (lightningTime > LightningDuration) lightningTime = -1f
                            }
                        }
                        lastFrameTime = frameTime
                    }
                }
            }
        }

        // 风横向速度（px/s）
        val windVx = windSlant * 220f

        Canvas(modifier = Modifier.fillMaxSize()) {
            // 优化: 根据强度调整参数
            val speedMultiplier = intensity.speed
            val alphaMultiplier = intensity.alpha
            val thicknessMultiplier = intensity.thickness

            // 绘制雨滴
            raindrops.forEach { drop ->
                val speedFactor = 180f * speedMultiplier
                val vx = drop.speedX * 35 + windVx
                val vy = drop.speedY * speedFactor
                val x = wrap(drop.x + animationTime * vx, size.width + 100f) - 50f
                val y = wrap(drop.y + animationTime * vy, size.height + drop.length) - drop.length
                val angle = if (windVx != 0f) slantAngle(vx, vy) else 0f

                // 雨滴垂直下落（有风时按倾斜角绘制）
                drawRainStreak(
                    x = x, y = y, length = drop.length,
                    width = drop.thickness * thicknessMultiplier,
                    alpha = drop.alpha * alphaMultiplier,
                    angle = angle, hard = true
                )

                drawCircle(
                    color = Color.White.copy(alpha = drop.alpha * alphaMultiplier * 0.8f),
                    radius = drop.thickness * thicknessMultiplier * 0.8f,
                    center = Offset(x + sin(angle) * drop.length, y + cos(angle) * drop.length)
                )
            }

            // 闪电：双闪包络强度
            val flash = if (lightningTime >= 0f) lightningIntensity(lightningTime) else 0f
            if (flash > 0f) {
                // 分叉闪电路径（归一化坐标，按画布缩放）
                val bolt = bolts[boltIndex]
                val path = Path()
                bolt.forEachIndexed { index, point ->
                    val px = point.first * size.width
                    val py = point.second * size.height
                    if (index == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                // 外层辉光
                drawPath(
                    path = path,
                    color = Color(0xFFEAF2FF).copy(alpha = 0.3f * flash),
                    style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                // 核心亮线
                drawPath(
                    path = path,
                    color = Color.White.copy(alpha = 0.9f * flash),
                    style = Stroke(width = 2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                // 整体屏幕闪烁
                drawRect(
                    color = Color.White.copy(alpha = flash * 0.15f),
                    topLeft = Offset.Zero,
                    size = size
                )
            }
        }
    }
}

/**
 * 闪电双闪包络：主闪（快速上升→衰减）→ 回闪（较弱二次闪光）→ 缓慢熄灭
 */
@Composable
internal fun SleetEffect(
    modifier: Modifier,
    intensity: WeatherIntensity = WeatherIntensity(),
    windSlant: Float = 0f,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()

        // 根据强度动态调整粒子数量
        val rainCount = (50 * intensity.particleCount).toInt().coerceIn(25, 100)
        val snowCount = (25 * intensity.particleCount).toInt().coerceIn(10, 60)

        val raindrops = remember(areaWidth, areaHeight, intensity.particleCount) { generateRaindrops(rainCount, areaWidth, areaHeight) }
        val snowflakes = remember(areaWidth, areaHeight, intensity.particleCount) { generateSnowflakes(snowCount, areaWidth, areaHeight) }
        var animationTime by remember { mutableStateOf(0f) }
        var lastFrameTime by remember { mutableStateOf(0L) }

        LaunchedEffect(animationsEnabled, frameRateLimiter) {
            if (!animationsEnabled) return@LaunchedEffect
            lastFrameTime = 0L
            while (isActive) {
                withFrameMillis { frameTime ->
                    if (frameRateLimiter.shouldRender(frameTime)) {
                        if (lastFrameTime > 0) {
                            val delta = (frameTime - lastFrameTime) / 1000f
                            animationTime += delta
                        }
                        lastFrameTime = frameTime
                    }
                }
            }
        }

        // 风横向速度（雨部分全量，雪部分弱化）
        val windVx = windSlant * 220f
        val windDrift = windVx * 0.25f

        Canvas(modifier = Modifier.fillMaxSize()) {
            // 优化: 根据强度调整参数
            val speedMultiplier = intensity.speed
            val sizeMultiplier = intensity.size
            val alphaMultiplier = intensity.alpha
            val thicknessMultiplier = intensity.thickness

            // 绘制雨滴
            raindrops.forEach { drop ->
                val speedFactor = 160f * speedMultiplier
                val vx = drop.speedX * 30 + windVx
                val vy = drop.speedY * speedFactor
                val x = wrap(drop.x + animationTime * vx, size.width + 100f) - 50f
                val y = wrap(drop.y + animationTime * vy, size.height + drop.length) - drop.length
                val angle = if (windVx != 0f) slantAngle(vx, vy) else 0f

                // 雨滴垂直下落
                drawRainStreak(
                    x = x, y = y, length = drop.length,
                    width = drop.thickness * thicknessMultiplier * 0.8f,
                    alpha = drop.alpha * alphaMultiplier * 0.8f,
                    angle = angle, hard = false
                )
            }

            // 绘制雪花
            snowflakes.forEach { flake ->
                val wobble = sin(animationTime * flake.wobbleSpeed + flake.wobbleOffset)
                val rawX = flake.x + wobble * flake.wobbleAmplitude + animationTime * windDrift
                val x = if (windDrift != 0f) {
                    wrap(rawX, size.width + flake.size * 4f) - flake.size * 2f
                } else {
                    rawX
                }
                val y = ((flake.y + animationTime * flake.speedY * speedMultiplier * 25) % (size.height + flake.size * 4)) - flake.size * 2

                val adjustedSize = flake.size * sizeMultiplier
                val adjustedAlpha = flake.alpha * alphaMultiplier

                drawGlow(
                    sprite = ParticleSprites.glowSoft,
                    centerX = x, centerY = y,
                    radius = adjustedSize * 2f,
                    alpha = adjustedAlpha * 0.4f
                )

                drawCircle(
                    color = Color.White.copy(alpha = adjustedAlpha * 0.8f),
                    radius = adjustedSize * 0.5f,
                    center = Offset(x, y)
                )
            }
        }
    }
}

// ============ 粒子生成函数 ============

