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

// 太阳配色
private val SunOuterColor = Color(0xFFFFD54F)  // 外层暖金
private val SunMidColor = Color(0xFFFFE082)    // 中层浅金
private val SunCoreColor = Color(0xFFFFC107)   // 核心边缘琥珀

/**
 * 天气效果覆盖层
 * 在背景上叠加逼真的粒子动画
 *
 * 性能与效果设计：
 * 1. 分级帧率控制 - 雨/雷/雨夹雪 60fps；雪/风 30fps；晴/夜/云/雾 20fps
 * 2. 省电模式感知 - 系统省电模式下粒子数量减半、帧率下调（EffectQuality.Low）
 * 3. 生命周期感知 - 页面不可见（后台/锁屏）时暂停动画循环
 * 4. 粒子精灵化 - 渐变光晕/雨丝预烘焙为位图（见 ParticleSprites.kt），逐帧零 Brush/Shader 分配
 * 5. 按屏生成 - 粒子按画布实际尺寸分布，大屏不再只有左半屏有粒子
 * 6. 天气切换交叉淡入淡出（按效果类型，强度微调不触发）
 * 7. 风数据驱动 - 雨丝倾斜角、云层漂移方向/速度、风粒子速度跟随实时风
 * 8. 晴天太阳（暖色光晕+白心核心慢呼吸，无射灯式窄射线）；闪电双闪序列 + 分叉闪电路径；晴夜流星
 */
@Composable
fun WeatherEffectOverlay(
    skycon: String?,
    isDay: Boolean,
    wind: WindInfo? = null,
    modifier: Modifier = Modifier
) {
    // 优化1: 省电模式感知 -> 动画质量档位
    val quality = if (rememberPowerSaveMode()) EffectQuality.Low else EffectQuality.High

    // 优化2: 分级帧率控制（质量档位变化时重建，动画循环会跟随重启）
    val precipLimiter = remember(quality) { FrameRateLimiter(targetFps = quality.precipFps) }   // 雨/雷/雨夹雪
    val mediumLimiter = remember(quality) { FrameRateLimiter(targetFps = quality.mediumFps) }   // 雪/风
    val ambientLimiter = remember(quality) { FrameRateLimiter(targetFps = quality.ambientFps) } // 晴/夜/云/雾

    // 优化3: 解析天气强度（叠加省电模式的粒子缩放）
    val intensity = remember(skycon, quality) {
        val base = parseWeatherIntensity(skycon)
        if (quality.particleScale != 1f) {
            base.copy(particleCount = base.particleCount * quality.particleScale)
        } else {
            base
        }
    }

    // 优化4: 风驱动参数（-1..1；0 = 无风或无数据，此时所有效果与原实现完全一致）
    val windSlant = remember(wind) { computeWindSlant(wind) }

    // 优化5: 生命周期感知 - 仅在页面可见（STARTED 及以上）时驱动动画
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animationsEnabled = lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    // 优化6: 天气切换交叉淡入淡出（按效果类型切换，同类型的强度微调不触发）
    val effectType = remember(skycon, isDay) { effectTypeOf(skycon, isDay) }
    Crossfade(
        targetState = effectType,
        animationSpec = tween(durationMillis = 600),
        label = "weather_effect_crossfade",
        modifier = modifier
    ) { type ->
        WeatherEffectContent(
            type = type,
            intensity = intensity,
            windSlant = windSlant,
            precipLimiter = precipLimiter,
            mediumLimiter = mediumLimiter,
            ambientLimiter = ambientLimiter,
            animationsEnabled = animationsEnabled,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/**
 * 天气效果内容渲染（内部函数）
 * 保持原有效果选择逻辑不变（与 effectTypeOf 一一对应）
 */
@Composable
private fun WeatherEffectContent(
    type: String,
    intensity: WeatherIntensity,
    windSlant: Float,
    precipLimiter: FrameRateLimiter,
    mediumLimiter: FrameRateLimiter,
    ambientLimiter: FrameRateLimiter,
    animationsEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    when (type) {
        "SUNNY_DAY" -> SunnyDayEffect(modifier, ambientLimiter, animationsEnabled)
        "CLEAR_NIGHT" -> ClearNightEffect(modifier, ambientLimiter, animationsEnabled)
        "PARTLY_CLOUDY_DAY" -> PartlyCloudyDayEffect(modifier, windSlant, ambientLimiter, animationsEnabled)
        "CLOUDY" -> CloudyEffect(modifier, windSlant, ambientLimiter, animationsEnabled)
        "THUNDER_SHOWER" -> ThunderShowerEffect(modifier, intensity, windSlant, precipLimiter, animationsEnabled)
        "SNOW" -> SnowEffect(modifier, intensity, windSlant, mediumLimiter, animationsEnabled)
        "SLEET" -> SleetEffect(modifier, intensity, windSlant, precipLimiter, animationsEnabled)
        "RAIN" -> RainEffect(modifier, intensity, windSlant, precipLimiter, animationsEnabled)
        "FOG" -> FogEffect(modifier, ambientLimiter, animationsEnabled)
        "WIND" -> WindEffect(modifier, windSlant, mediumLimiter, animationsEnabled)
        // "NONE" -> 不渲染任何效果（与原实现行为一致）
    }
}

/**
 * 天气效果类型（用于切换过渡：同类型强度变化不触发 Crossfade）
 *
 * 归类走 [classifyWeather]，与背景渐变、玻璃配色共用同一套天气族判定，
 * 避免「粒子层下雪、渐变层却是晴天蓝」这类跨层错配。
 */
private fun effectTypeOf(skycon: String?, isDay: Boolean): String {
    return when (classifyWeather(skycon)) {
        WeatherFamily.Clear -> if (isDay) "SUNNY_DAY" else "CLEAR_NIGHT"
        // 多云夜间复用晴夜（星空），与历史行为一致
        WeatherFamily.PartlyCloudy -> if (isDay) "PARTLY_CLOUDY_DAY" else "CLEAR_NIGHT"
        WeatherFamily.Cloudy -> "CLOUDY"
        WeatherFamily.Thunder -> "THUNDER_SHOWER"
        WeatherFamily.Rain -> "RAIN"
        WeatherFamily.Snow -> "SNOW"
        WeatherFamily.Sleet -> "SLEET"
        // 冰雹暂无专属粒子效果
        WeatherFamily.Hail -> "NONE"
        WeatherFamily.Haze -> "FOG"
        WeatherFamily.Wind -> "WIND"
        // 无数据（启动加载中）时不渲染粒子效果，避免先闪出晴天特效再切换到实际天气
        WeatherFamily.Unknown -> "NONE"
    }
}

/**
 * 计算风驱动系数（-1..1）
 * 风向为"来向"（0=北，90=东），屏幕水平速度分量 = -sin(direction)
 * 60km/h ≈ 7级风作为满强度
 */
private fun DrawScope.drawSun(animationTime: Float, dim: Float = 1f) {
    val sunX = size.width * 0.74f
    val sunY = size.height * 0.15f
    val breath = 0.93f + 0.07f * sin(animationTime * 0.5f)
    val base = size.width

    // 外层暖色大光晕
    drawGlow(
        sprite = ParticleSprites.glowSoft,
        centerX = sunX, centerY = sunY,
        radius = base * 0.30f * breath,
        alpha = 0.30f * dim,
        colorFilter = ParticleSprites.tint(SunOuterColor)
    )
    // 中层光晕
    drawGlow(
        sprite = ParticleSprites.glowSoft,
        centerX = sunX, centerY = sunY,
        radius = base * 0.17f * breath,
        alpha = 0.45f * dim,
        colorFilter = ParticleSprites.tint(SunMidColor)
    )
    // 核心（白心暖边）
    drawGlow(
        sprite = ParticleSprites.whiteCoreGlow(SunCoreColor, midAlpha = 0.85f),
        centerX = sunX, centerY = sunY,
        radius = base * 0.085f * breath,
        alpha = 0.95f * dim
    )
    // 太阳圆面（轻微实感，帮助识别为太阳）
    drawCircle(
        color = Color.White.copy(alpha = 0.85f * dim),
        radius = base * 0.038f * breath,
        center = Offset(sunX, sunY)
    )
}

/**
 * 晴天效果 - 阳光光束
 */
@Composable
private fun SunnyDayEffect(
    modifier: Modifier,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        val sunBeams = remember(areaWidth, areaHeight) { generateSunBeams(areaWidth, areaHeight) }

        // 粒子位置动画（delta 时间累加，避免长时间运行后大浮点精度抖动）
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

        Canvas(modifier = Modifier.fillMaxSize()) {
            // 阳光光晕效果（精灵化：零逐帧分配，渲染结果与原径向渐变等价）
            sunBeams.forEach { beam ->
                val pulse = sin(animationTime * beam.pulseSpeed + beam.pulseOffset)
                val currentAlpha = (beam.alpha * (0.6f + 0.4f * pulse)).coerceIn(0f, 1f)
                val currentSize = beam.size * (0.95f + 0.05f * pulse)

                // 缓慢移动
                val x = wrap(beam.x + animationTime * beam.speedX * 15, size.width + beam.size * 2) - beam.size
                val y = beam.y + sin(animationTime * 0.3f + beam.pulseOffset) * 15f

                val beamTint = ParticleSprites.tint(beam.color)

                // 外层大光晕
                drawGlow(
                    sprite = ParticleSprites.glowSoft,
                    centerX = x, centerY = y,
                    radius = currentSize * 2.5f,
                    alpha = currentAlpha * 0.3f,
                    colorFilter = beamTint
                )

                // 中层光晕
                drawGlow(
                    sprite = ParticleSprites.glowSoft,
                    centerX = x, centerY = y,
                    radius = currentSize * 1.5f,
                    alpha = currentAlpha * 0.5f,
                    colorFilter = beamTint
                )

                // 核心光斑（白心彩色边缘）
                drawGlow(
                    sprite = ParticleSprites.whiteCoreGlow(beam.color, midAlpha = 0.75f),
                    centerX = x, centerY = y,
                    radius = currentSize * 0.6f,
                    alpha = currentAlpha * 0.8f
                )
            }


        }
    }
}

/**
 * 多云白天效果 - 阳光+云朵
 */
@Composable
private fun PartlyCloudyDayEffect(
    modifier: Modifier,
    windSlant: Float = 0f,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        val sunBeams = remember(areaWidth, areaHeight) { generateSunBeams(areaWidth, areaHeight) }
        val cloudsMid = remember(areaWidth, areaHeight) { generateCloudsMid(areaWidth, areaHeight) }
        val cloudsNear = remember(areaWidth, areaHeight) { generateCloudsNear(areaWidth, areaHeight) }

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

        // 风对云层的影响：方向 + 速度倍率（无风时因子为 1，与原实现一致）
        val cloudWindFactor = if (windSlant != 0f) sign(windSlant) * (1f + abs(windSlant) * 1.5f) else 1f

        Canvas(modifier = Modifier.fillMaxSize()) {
            // 阳光光晕（较少，精灵化）
            sunBeams.take(6).forEach { beam ->
                val pulse = sin(animationTime * beam.pulseSpeed + beam.pulseOffset)
                val currentAlpha = (beam.alpha * 0.6f * (0.6f + 0.4f * pulse)).coerceIn(0f, 1f)
                val currentSize = beam.size * (0.95f + 0.05f * pulse)

                val x = wrap(beam.x + animationTime * beam.speedX * 15, size.width + beam.size * 2) - beam.size
                val y = beam.y + sin(animationTime * 0.3f + beam.pulseOffset) * 15f

                drawGlow(
                    sprite = ParticleSprites.glowSoft,
                    centerX = x, centerY = y,
                    radius = currentSize * 2f,
                    alpha = currentAlpha * 0.35f,
                    colorFilter = ParticleSprites.tint(beam.color)
                )
            }

            // 中景云层
            cloudsMid.forEach { cloud ->
                drawCloud(cloud, animationTime, speedFactor = 10f, alphaFactor = 0.8f, windFactor = cloudWindFactor)
            }

            // 近景云层
            cloudsNear.forEach { cloud ->
                drawCloud(cloud, animationTime, speedFactor = 16f, alphaFactor = 1f, windFactor = cloudWindFactor)
            }
        }
    }
}

/**
 * 晴夜效果 - 星星闪烁 + 流星
 */
@Composable
private fun ClearNightEffect(
    modifier: Modifier,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        val stars = remember(areaWidth, areaHeight) { generateStars(areaWidth, areaHeight) }
        var animationTime by remember { mutableStateOf(0f) }
        var lastFrameTime by remember { mutableStateOf(0L) }

        // 流星状态：间隔 8-15 秒随机划过一颗
        var meteor by remember { mutableStateOf<Meteor?>(null) }
        var meteorStartTime by remember { mutableStateOf(0f) }
        var nextMeteorTime by remember { mutableStateOf(5f + Random.nextFloat() * 6f) }

        LaunchedEffect(animationsEnabled, frameRateLimiter) {
            if (!animationsEnabled) return@LaunchedEffect
            lastFrameTime = 0L
            while (isActive) {
                withFrameMillis { frameTime ->
                    if (frameRateLimiter.shouldRender(frameTime)) {
                        if (lastFrameTime > 0) {
                            val delta = (frameTime - lastFrameTime) / 1000f
                            animationTime += delta

                            // 流星调度
                            val active = meteor
                            if (active == null) {
                                if (animationTime >= nextMeteorTime) {
                                    meteor = generateMeteor()
                                    meteorStartTime = animationTime
                                }
                            } else if (animationTime - meteorStartTime > active.duration) {
                                meteor = null
                                nextMeteorTime = animationTime + 8f + Random.nextFloat() * 7f
                            }
                        }
                        lastFrameTime = frameTime
                    }
                }
            }
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            stars.forEach { star ->
                // 闪烁效果
                val twinkle = sin(animationTime * star.twinkleSpeed + star.twinkleOffset)
                val currentAlpha = (star.maxAlpha * (0.5f + 0.5f * twinkle)).coerceIn(0f, 1f)

                // 光晕（精灵化）
                drawGlow(
                    sprite = ParticleSprites.glowSoft,
                    centerX = star.x, centerY = star.y,
                    radius = star.size * 3f,
                    alpha = currentAlpha * 0.6f
                )

                // 核心
                drawCircle(
                    color = Color.White.copy(alpha = currentAlpha),
                    radius = star.size * 0.5f,
                    center = Offset(star.x, star.y)
                )

                // 十字光芒
                val rayLength = star.size * 2f * (0.8f + 0.2f * twinkle)
                val rayAlpha = currentAlpha * 0.5f

                drawLine(
                    color = Color.White.copy(alpha = rayAlpha),
                    start = Offset(star.x - rayLength, star.y),
                    end = Offset(star.x + rayLength, star.y),
                    strokeWidth = 0.5f
                )

                drawLine(
                    color = Color.White.copy(alpha = rayAlpha),
                    start = Offset(star.x, star.y - rayLength),
                    end = Offset(star.x, star.y + rayLength),
                    strokeWidth = 0.5f
                )
            }

            // 流星（彗尾渐变沿运动方向旋转，正弦包络淡入淡出）
            meteor?.let { m ->
                val elapsed = animationTime - meteorStartTime
                val progress = (elapsed / m.duration).coerceIn(0f, 1f)
                val fade = sin(progress * PI.toFloat())
                val headX = m.startX * size.width + m.dirX * m.speed * elapsed
                val headY = m.startY * size.height + m.dirY * m.speed * elapsed
                if (fade > 0f && headX >= -50f && headX <= size.width + 50f && headY <= size.height + 50f) {
                    val tailLength = m.speed * 0.16f
                    val angle = atan2(m.dirX, m.dirY)
                    withTransform({
                        rotate(degrees = angle * RadToDeg, pivot = Offset(headX, headY))
                    }) {
                        drawStreak(
                            sprite = ParticleSprites.rainStreakHard,
                            x = headX, top = headY - tailLength,
                            width = 2.5f, height = tailLength,
                            alpha = 0.85f * fade
                        )
                    }
                    drawGlow(
                        sprite = ParticleSprites.glowSoft,
                        centerX = headX, centerY = headY,
                        radius = 5f,
                        alpha = 0.7f * fade
                    )
                }
            }
        }
    }
}

/**
 * 雨天效果 - 4层雨效果 + 底部水雾
 * 支持天气强度调整（小雨、中雨、大雨、暴雨）
 * 支持风驱动倾斜（无风数据时与原实现完全一致）
 *
 * 4层结构：
 * 1. 远景层（far）：小、淡、慢，模拟远处的雨
 * 2. 中远景层（mid-far）：中等大小和透明度
 * 3. 中近景层（mid-near）：较大、较明显
 * 4. 近景层（near）：最大、最明显、最快
 */
@Composable
private fun CloudyEffect(
    modifier: Modifier,
    windSlant: Float = 0f,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        val cloudsFar = remember(areaWidth, areaHeight) { generateCloudsFar(areaWidth, areaHeight) }
        val cloudsMid = remember(areaWidth, areaHeight) { generateCloudsMid(areaWidth, areaHeight) }
        val cloudsNear = remember(areaWidth, areaHeight) { generateCloudsNear(areaWidth, areaHeight) }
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

        // 风对云层的影响：方向 + 速度倍率（无风时因子为 1，与原实现一致）
        val cloudWindFactor = if (windSlant != 0f) sign(windSlant) * (1f + abs(windSlant) * 1.5f) else 1f

        Canvas(modifier = Modifier.fillMaxSize()) {
            // 远景云层（更小、更淡、更慢）
            cloudsFar.forEach { cloud ->
                drawCloud(cloud, animationTime, speedFactor = 5f, alphaFactor = 0.4f, windFactor = cloudWindFactor)
            }

            // 中景云层
            cloudsMid.forEach { cloud ->
                drawCloud(cloud, animationTime, speedFactor = 10f, alphaFactor = 0.7f, windFactor = cloudWindFactor)
            }

            // 近景云层（更大、更明显、更快）
            cloudsNear.forEach { cloud ->
                drawCloud(cloud, animationTime, speedFactor = 18f, alphaFactor = 1f, windFactor = cloudWindFactor)
            }
        }
    }
}

/**
 * 绘制单朵云（精灵化：原 5 个径向渐变圆 → 5 次位图绘制，渐变剖面保持一致）
 * @param windFactor 风因子（方向+速度倍率），为 1 时与原实现完全一致
 */
private fun DrawScope.drawCloud(
    cloud: Cloud,
    animationTime: Float,
    speedFactor: Float,
    alphaFactor: Float,
    windFactor: Float = 1f
) {
    val x = wrap(cloud.x + animationTime * cloud.speedX * speedFactor * windFactor, size.width + cloud.width * 2) - cloud.width
    val y = cloud.y + sin(animationTime * 0.12f + cloud.y * 0.003f) * 6f

    val centerX = x + cloud.width / 2
    val centerY = y + cloud.height / 2
    val alpha = cloud.alpha * alphaFactor

    // 云朵主体（大椭圆）
    drawGlow(
        sprite = ParticleSprites.glowCloudMain,
        centerX = centerX, centerY = centerY,
        radius = cloud.width * 0.55f,
        alpha = alpha * 0.7f
    )

    // 左侧凸起
    drawGlow(
        sprite = ParticleSprites.glowCloudLeft,
        centerX = x + cloud.width * 0.2f,
        centerY = centerY - cloud.height * 0.1f,
        radius = cloud.width * 0.38f,
        alpha = alpha * 0.65f
    )

    // 右侧凸起
    drawGlow(
        sprite = ParticleSprites.glowSoft,
        centerX = x + cloud.width * 0.8f,
        centerY = centerY + cloud.height * 0.05f,
        radius = cloud.width * 0.32f,
        alpha = alpha * 0.6f
    )

    // 顶部凸起
    drawGlow(
        sprite = ParticleSprites.glowCloudTop,
        centerX = centerX + cloud.width * 0.15f,
        centerY = centerY - cloud.height * 0.35f,
        radius = cloud.width * 0.28f,
        alpha = alpha * 0.55f
    )

    // 底部阴影
    drawGlow(
        sprite = ParticleSprites.glowSoft,
        centerX = centerX,
        centerY = centerY + cloud.height * 0.25f,
        radius = cloud.width * 0.45f,
        alpha = alpha * 0.3f
    )
}

/**
 * 雾天效果 - 浓雾弥漫
 */
@Composable
private fun FogEffect(
    modifier: Modifier,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        val fogLayers = remember(areaWidth, areaHeight) { generateFogLayers(areaWidth, areaHeight) }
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

        Canvas(modifier = Modifier.fillMaxSize()) {
            fogLayers.forEach { fog ->
                // 缓慢漂浮
                val x = wrap(fog.x + animationTime * fog.speedX * 8, size.width + fog.size * 2) - fog.size
                val y = fog.y + sin(animationTime * 0.2f + fog.y * 0.008f) * 12f

                // 雾气团（精灵化）
                drawGlow(
                    sprite = ParticleSprites.glowFog,
                    centerX = x, centerY = y,
                    radius = fog.size,
                    alpha = fog.alpha
                )
            }
        }
    }
}

/**
 * 大风效果
 * 支持风驱动方向/速度（无风数据时与原实现完全一致）
 */
@Composable
private fun WindEffect(
    modifier: Modifier,
    windSlant: Float = 0f,
    frameRateLimiter: FrameRateLimiter = FrameRateLimiter(),
    animationsEnabled: Boolean = true
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        val windParticles = remember(areaWidth, areaHeight) { generateWindParticles(areaWidth, areaHeight) }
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

        // 风因子：方向 + 速度倍率（无风数据时因子为 1，与原实现一致）
        val windFactor = if (windSlant != 0f) sign(windSlant) * (0.7f + abs(windSlant) * 1.3f) else 1f

        Canvas(modifier = Modifier.fillMaxSize()) {
            windParticles.forEach { wind ->
                // 快速水平移动
                val x = wrap(wind.x + animationTime * wind.speedX * 50 * windFactor, size.width + wind.size * 3) - wind.size * 1.5f
                val y = wind.y + sin(animationTime * 0.5f + wind.y * 0.01f) * 15f

                val radiusX = wind.size * wind.scaleX
                val radiusY = wind.size * wind.scaleY

                // 拉长的椭圆形（保持原实现行为：按最大半径绘制圆形光晕）
                drawGlow(
                    sprite = ParticleSprites.glowSoft,
                    centerX = x, centerY = y,
                    radius = radiusX.coerceAtLeast(radiusY),
                    alpha = wind.alpha
                )
            }
        }
    }
}

/**
 * 雷阵雨效果 - 雨滴 + 双闪闪电序列 + 分叉闪电路径
 * 支持天气强度调整、风驱动倾斜
 */
