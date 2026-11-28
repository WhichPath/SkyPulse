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

/** 弧度转角度 */
internal const val RadToDeg = 57.29578f

/** 雨丝最大倾斜角（弧度，约 20°），防止强风下角度失真 */
internal const val MaxRainSlantRad = 0.349f

/** 闪电序列总时长（秒） */
internal const val LightningDuration = 0.5f

internal fun computeWindSlant(wind: WindInfo?): Float {
    if (wind == null || wind.speedKmh <= 0f) return 0f
    val strength = (wind.speedKmh / 60f).coerceIn(0f, 1f)
    val horizontal = (-sin(Math.toRadians(wind.directionDeg.toDouble()))).toFloat()
    return horizontal * strength
}

/**
 * 数学取模（结果恒为非负），修复原实现中负速度粒子随时间永久移出屏幕的问题
 */
internal fun wrap(value: Float, modulo: Float): Float = ((value % modulo) + modulo) % modulo

/**
 * 雨丝倾斜角：由水平/垂直速度比决定，限制在 ±20° 内
 */
internal fun slantAngle(vx: Float, vy: Float): Float =
    atan2(vx, vy).coerceIn(-MaxRainSlantRad, MaxRainSlantRad)

/**
 * 绘制雨丝（无风时走原路径零额外开销；有风时绕顶点旋转）
 */
internal fun DrawScope.drawRainStreak(
    x: Float, y: Float, length: Float, width: Float, alpha: Float,
    angle: Float, hard: Boolean
) {
    val sprite = if (hard) ParticleSprites.rainStreakHard else ParticleSprites.rainStreakSoft
    if (angle == 0f) {
        drawStreak(sprite, x, y, width, length, alpha)
    } else {
        // 用原生 Canvas 旋转替代 withTransform：每帧每雨滴零 lambda 分配
        val canvas = drawContext.canvas
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(angle * RadToDeg)
        canvas.translate(-x, -y)
        try {
            drawStreak(sprite, x, y, width, length, alpha)
        } finally {
            canvas.restore()
        }
    }
}

/**
 * 绘制太阳（屏幕右上方）：外层暖色光晕 + 中层光晕 + 白心核心 + 微实感圆面，
 * 约 12.6s 慢呼吸。替代原窄条状“射灯”射线，可读性更贴近真实阳光。
 * @param dim 整体强度系数（多云时降低）
 */
internal fun generateRainLayer(count: Int, width: Float, height: Float, isFar: Boolean): List<Raindrop> {
    return List(count) {
        val speed = if (isFar) {
            Random.nextFloat() * 4f + 6f  // 远景更慢
        } else {
            Random.nextFloat() * 8f + 12f
        }
        Raindrop(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height,
            alpha = if (isFar) {
                Random.nextFloat() * 0.15f + 0.05f  // 远景更淡
            } else {
                Random.nextFloat() * 0.3f + 0.2f
            },
            size = if (isFar) {
                Random.nextFloat() * 1f + 0.3f  // 远景更小
            } else {
                Random.nextFloat() * 1.5f + 0.5f
            },
            speedX = Random.nextFloat() * 1.5f - 0.3f,
            speedY = speed,
            length = if (isFar) {
                Random.nextFloat() * 12f + 8f  // 远景更短
            } else {
                Random.nextFloat() * 22f + 15f
            },
            thickness = if (isFar) {
                Random.nextFloat() * 0.6f + 0.3f  // 远景更细
            } else {
                Random.nextFloat() * 1.2f + 0.6f
            }
        )
    }
}

/**
 * 雪天效果 - 雪花飘落
 * 支持天气强度调整（小雪、中雪、大雪、暴雪）
 * 支持风驱动侧移（无风数据时与原实现完全一致）
 */
internal fun lightningIntensity(t: Float): Float = when {
    t < 0.05f -> t / 0.05f
    t < 0.16f -> 1f - (t - 0.05f) / 0.11f * 0.85f
    t < 0.22f -> 0.15f + (t - 0.16f) / 0.06f * 0.55f
    t < LightningDuration -> 0.7f * (1f - (t - 0.22f) / (LightningDuration - 0.22f))
    else -> 0f
}

/**
 * 生成分叉闪电路径（归一化坐标 0..1，中点位移算法）
 */
internal fun generateLightningBolt(): List<Pair<Float, Float>> {
    val startX = 0.25f + Random.nextFloat() * 0.5f
    val endY = 0.35f + Random.nextFloat() * 0.2f
    var points = mutableListOf(
        startX to -0.02f,
        (startX + (Random.nextFloat() - 0.5f) * 0.15f) to endY
    )
    repeat(4) {
        val displaced = mutableListOf<Pair<Float, Float>>()
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            displaced.add(a)
            val midX = (a.first + b.first) * 0.5f + (Random.nextFloat() - 0.5f) * 0.05f
            val midY = (a.second + b.second) * 0.5f
            displaced.add(midX to midY)
        }
        displaced.add(points.last())
        points = displaced
    }
    return points
}

/**
 * 雨夹雪效果 - 雨滴 + 雪花混合
 * 支持天气强度调整、风驱动
 */
internal data class SunBeam(
    val x: Float,
    val y: Float,
    val alpha: Float,
    val size: Float,
    val speedX: Float,
    val speedY: Float,
    val pulseSpeed: Float,
    val pulseOffset: Float,
    val color: Color
)

internal data class FloatingMote(
    val x: Float,
    val y: Float,
    val alpha: Float,
    val size: Float,
    val speedX: Float,
    val speedY: Float,
    val pulseSpeed: Float,
    val pulseOffset: Float,
    val color: Color
)

internal data class Cloud(
    val x: Float,
    val y: Float,
    val alpha: Float,
    val width: Float,
    val height: Float,
    val speedX: Float
)

internal data class Star(
    val x: Float,
    val y: Float,
    val size: Float,
    val twinkleSpeed: Float,
    val twinkleOffset: Float,
    val maxAlpha: Float
)

internal data class Raindrop(
    val x: Float,
    val y: Float,
    val alpha: Float,
    val size: Float,
    val speedX: Float,
    val speedY: Float,
    val length: Float,
    val thickness: Float
)

internal data class RainMist(
    val x: Float,
    val y: Float,
    val alpha: Float,
    val size: Float,
    val speedX: Float
)

internal data class Snowflake(
    val x: Float,
    val y: Float,
    val alpha: Float,
    val size: Float,
    val speedX: Float,
    val speedY: Float,
    val wobbleAmplitude: Float,
    val wobbleSpeed: Float,
    val wobbleOffset: Float
)

internal data class WindP(
    val x: Float,
    val y: Float,
    val alpha: Float,
    val size: Float,
    val speedX: Float,
    val speedY: Float,
    val scaleX: Float,
    val scaleY: Float
)

internal data class FogLayer(
    val x: Float,
    val y: Float,
    val alpha: Float,
    val size: Float,
    val speedX: Float
)

/**
 * 流星数据（startX/startY 为归一化坐标 0..1，dirX/dirY 为运动方向单位向量）
 */
internal data class Meteor(
    val startX: Float,
    val startY: Float,
    val dirX: Float,
    val dirY: Float,
    val speed: Float,
    val duration: Float
)

internal fun generateSunBeams(width: Float, height: Float): List<SunBeam> {
    val colors = listOf(
        Color(0xFFFFF9C4),  // 暖黄
        Color(0xFFFFECB3),  // 浅橙
        Color(0xFFFFF8E1),  // 奶白
        Color(0xFFFFD54F),  // 金色
        Color(0xFFFFF176)   // 亮黄
    )
    return List(12) {
        SunBeam(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height * 0.8f,
            alpha = Random.nextFloat() * 0.15f + 0.1f,  // 0.1-0.25（更明显）
            size = Random.nextFloat() * 80f + 60f,  // 60-140（更大）
            speedX = Random.nextFloat() * 0.3f - 0.15f,
            speedY = Random.nextFloat() * 0.15f - 0.075f,
            pulseSpeed = Random.nextFloat() * 0.8f + 0.3f,  // 更慢的脉动
            pulseOffset = Random.nextFloat() * PI.toFloat() * 2f,
            color = colors[Random.nextInt(colors.size)]
        )
    }
}

internal fun generateFloatingMotes(width: Float, height: Float): List<FloatingMote> {
    val colors = listOf(
        Color(0xFFFFF9C4),  // 暖黄
        Color(0xFFFFECB3),  // 浅橙
        Color(0xFFFFF8E1),  // 奶白
        Color(0xFFFFD54F),  // 金色
        Color(0xFFFFFFE0)   // 浅黄
    )
    return List(30) {
        FloatingMote(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height,
            alpha = Random.nextFloat() * 0.2f + 0.1f,  // 0.1-0.3
            size = Random.nextFloat() * 3f + 1f,  // 1-4
            speedX = Random.nextFloat() * 0.6f - 0.3f,
            speedY = Random.nextFloat() * 0.4f - 0.2f,
            pulseSpeed = Random.nextFloat() * 2f + 1f,
            pulseOffset = Random.nextFloat() * PI.toFloat() * 2f,
            color = colors[Random.nextInt(colors.size)]
        )
    }
}

internal fun generateStars(width: Float, height: Float): List<Star> {
    return List(25) {
        Star(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height * 0.7f,
            size = Random.nextFloat() * 2f + 0.8f,
            twinkleSpeed = Random.nextFloat() * 2.5f + 0.8f,
            twinkleOffset = Random.nextFloat() * PI.toFloat() * 2f,
            maxAlpha = Random.nextFloat() * 0.4f + 0.25f
        )
    }
}

internal fun generateRaindrops(count: Int, width: Float, height: Float): List<Raindrop> {
    return List(count) {
        val speed = Random.nextFloat() * 8f + 12f
        Raindrop(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height,
            alpha = Random.nextFloat() * 0.3f + 0.2f,  // 0.2-0.5（更明显）
            size = Random.nextFloat() * 1.5f + 0.5f,
            speedX = Random.nextFloat() * 1.8f - 0.4f,
            speedY = speed,
            length = Random.nextFloat() * 22f + 15f,  // 15-37（更长）
            thickness = Random.nextFloat() * 1.2f + 0.6f  // 0.6-1.8（更粗）
        )
    }
}

// 底部水雾
internal fun generateRainMist(width: Float): List<RainMist> {
    return List(10) {
        RainMist(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * 150f + 50f,  // 底部区域
            alpha = Random.nextFloat() * 0.12f + 0.05f,  // 0.05-0.17
            size = Random.nextFloat() * 200f + 100f,  // 100-300
            speedX = Random.nextFloat() * 1f + 0.3f  // 0.3-1.3
        )
    }
}

internal fun generateSnowflakes(count: Int, width: Float, height: Float): List<Snowflake> {
    return List(count) {
        Snowflake(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height,
            alpha = Random.nextFloat() * 0.35f + 0.25f,
            size = Random.nextFloat() * 3.5f + 1.5f,
            speedX = Random.nextFloat() * 1.2f - 0.6f,
            speedY = Random.nextFloat() * 1.8f + 0.8f,
            wobbleAmplitude = Random.nextFloat() * 25f + 8f,
            wobbleSpeed = Random.nextFloat() * 1.8f + 0.8f,
            wobbleOffset = Random.nextFloat() * PI.toFloat() * 2f
        )
    }
}

// 远景云层（小、淡、慢）
internal fun generateCloudsFar(width: Float, height: Float): List<Cloud> {
    return List(4) {
        Cloud(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height * 0.2f + height * 0.025f,
            alpha = Random.nextFloat() * 0.12f + 0.06f,  // 0.06-0.18
            width = Random.nextFloat() * 120f + 80f,  // 80-200
            height = Random.nextFloat() * 35f + 20f,  // 20-55
            speedX = Random.nextFloat() * 0.4f + 0.2f  // 0.2-0.6
        )
    }
}

// 中景云层
internal fun generateCloudsMid(width: Float, height: Float): List<Cloud> {
    return List(5) {
        Cloud(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height * 0.3f + height * 0.05f,
            alpha = Random.nextFloat() * 0.15f + 0.1f,  // 0.1-0.25
            width = Random.nextFloat() * 180f + 120f,  // 120-300
            height = Random.nextFloat() * 50f + 30f,  // 30-80
            speedX = Random.nextFloat() * 0.6f + 0.3f  // 0.3-0.9
        )
    }
}

// 近景云层（大、明显、快）
internal fun generateCloudsNear(width: Float, height: Float): List<Cloud> {
    return List(3) {
        Cloud(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height * 0.25f + height * 0.1f,
            alpha = Random.nextFloat() * 0.18f + 0.12f,  // 0.12-0.3
            width = Random.nextFloat() * 250f + 180f,  // 180-430
            height = Random.nextFloat() * 70f + 45f,  // 45-115
            speedX = Random.nextFloat() * 0.8f + 0.5f  // 0.5-1.3
        )
    }
}

internal fun generateWindParticles(width: Float, height: Float): List<WindP> {
    return List(20) {
        WindP(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height,
            alpha = Random.nextFloat() * 0.08f + 0.02f,
            size = Random.nextFloat() * 120f + 40f,
            speedX = Random.nextFloat() * 3.5f + 2.5f,
            speedY = Random.nextFloat() * 0.4f - 0.2f,
            scaleX = Random.nextFloat() * 0.6f + 1.0f,
            scaleY = Random.nextFloat() * 0.15f + 0.15f
        )
    }
}

internal fun generateFogLayers(width: Float, height: Float): List<FogLayer> {
    return List(15) {
        FogLayer(
            x = Random.nextFloat() * width,
            y = Random.nextFloat() * height * 0.9f,
            alpha = Random.nextFloat() * 0.18f + 0.1f,  // 0.1-0.28
            size = Random.nextFloat() * 250f + 120f,  // 120-370
            speedX = Random.nextFloat() * 0.6f + 0.2f  // 0.2-0.8
        )
    }
}

/**
 * 生成一颗流星（从顶部区域斜向划过）
 */
internal fun generateMeteor(): Meteor {
    val angleDeg = Random.nextFloat() * 20f + 30f  // 与水平夹角 30°-50°
    val toRight = Random.nextBoolean()
    val rad = Math.toRadians(angleDeg.toDouble())
    return Meteor(
        startX = if (toRight) Random.nextFloat() * 0.45f + 0.15f else Random.nextFloat() * 0.45f + 0.4f,
        startY = Random.nextFloat() * 0.2f + 0.02f,
        dirX = (cos(rad) * if (toRight) 1.0 else -1.0).toFloat(),
        dirY = sin(rad).toFloat(),
        speed = Random.nextFloat() * 400f + 700f,   // 700-1100 px/s
        duration = Random.nextFloat() * 0.4f + 0.7f // 0.7-1.1s
    )
}
