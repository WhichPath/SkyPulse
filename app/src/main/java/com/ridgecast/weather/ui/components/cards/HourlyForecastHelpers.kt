package com.ridgecast.weather.ui.components.cards

import com.ridgecast.weather.ui.components.common.*
import com.ridgecast.weather.ui.components.glass.*
import com.ridgecast.weather.ui.components.icons.*

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import com.ridgecast.weather.ui.theme.SkyPulseDesignSystem
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ridgecast.weather.model.DailyAstro
import com.ridgecast.weather.model.HourlyForecast
import com.ridgecast.weather.model.HourlyWind
import com.ridgecast.weather.ui.theme.*
import com.ridgecast.weather.ui.screen.LocalSkipCardAnimation
import com.ridgecast.weather.util.WeatherFamily
import com.ridgecast.weather.util.WeatherUtils
import com.ridgecast.weather.util.resolvedHourlyAqi
import com.ridgecast.weather.util.classifyWeather
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val HOUR_WIDTH = 64
internal val SIDE_PADDING = 12

/** 滑出该小时数后浮出「回到现在」按钮 */
internal const val BACK_TO_NOW_THRESHOLD_HOURS = 72

/** 超过该滚动速度（px/s）即视为快速滑动，渲染降级为占位 */
internal const val FAST_SCROLL_PX_PER_SEC = 2200f

/** 停止滚动多久后恢复完整渲染（ms） */
internal const val FAST_SCROLL_SETTLE_MS = 140L

// ============ Hourly Parameter Colors (低饱和度，兼容毛玻璃主题) ============
internal object HourlyParamColors {
    // AQI — 两种绿色：亮色背景用深绿，暗色背景用浅绿
    val AqiExcellentBright = Color(0xFF43A047)  // 优 亮色背景（晴/多云白天）
    val AqiExcellentDark = Color(0xFF81C784)    // 优 暗色背景（阴/雨/夜）
    val AqiGood = Color(0xFFFFD54F)        // 良 51-100 暖金
    val AqiLight = Color(0xFFFFB74D)       // 轻度 101-150 柔橙
    val AqiModerate = Color(0xFFE57373)    // 中度 151-200 柔红
    val AqiHeavy = Color(0xFFCE93D8)       // 重度 201-300 柔紫
    val AqiSevere = Color(0xFFA1887F)      // 严重 300+ 棕灰

    // UV
    val UvWeakBright = Color(0xFF43A047)   // 无/很弱 0-2 亮色背景（与空气优一致）
    val UvWeakDark = Color(0xFF81C784)     // 无/很弱 0-2 暗色背景（与空气优一致）
    val UvLow = Color(0xFFFFD54F)          // 弱 3-4 暖金
    val UvMedium = Color(0xFFFFB74D)       // 中等 5-6 柔橙
    val UvStrong = Color(0xFFEF9A9A)       // 强 7-9 柔粉红
    val UvVeryStrong = Color(0xFFCE93D8)   // 极强 10+ 柔紫

}

internal fun aqiLabel(aqi: Double?, category: String? = null): String {
    if (aqi == null) return ""
    val v = aqi.toInt()
    // 优级只显示数字，保持逐时行的紧凑观感（与历史行为一致）。
    if (v <= 50) return "$v"
    // 官方 indexes 自带等级文案（如中国区「良」）时优先使用，
    // 避免把国标 AQI 数值套进美标阈值后出现「82 中等」这类错位描述。
    // 国标「轻度污染」等长文案压缩为两字，保证 62dp 标签不溢出。
    shortAqiCategory(category)?.let { return "$v $it" }
    return when {
        v <= 100 -> "$v 中等"
        v <= 150 -> "$v 敏感"
        v <= 200 -> "$v 不健康"
        v <= 300 -> "$v 重度"
        else -> "$v 危险"
    }
}

internal fun shortAqiCategory(category: String?): String? {
    val text = category?.trim().orEmpty()
    if (text.isEmpty()) return null
    return when {
        text.contains("优") -> "优"
        text.contains("良") -> "良"
        text.contains("轻度") -> "轻度"
        text.contains("中度") -> "中度"
        text.contains("重度") -> "重度"
        text.contains("严重") -> "严重"
        text.length <= 2 -> text
        else -> null
    }
}

internal fun aqiColor(aqi: Double?, isBrightBg: Boolean = true): Color {
    if (aqi == null) return TextDisabled
    val v = aqi.toInt()
    return when {
        v <= 50 -> if (isBrightBg) HourlyParamColors.AqiExcellentBright else HourlyParamColors.AqiExcellentDark
        v <= 100 -> HourlyParamColors.AqiGood
        v <= 150 -> HourlyParamColors.AqiLight
        v <= 200 -> HourlyParamColors.AqiModerate
        v <= 300 -> HourlyParamColors.AqiHeavy
        else -> HourlyParamColors.AqiSevere
    }
}

internal fun uvLabel(uvIndex: String?): String {
    if (uvIndex.isNullOrBlank()) return ""
    val v = uvIndex.toIntOrNull() ?: return ""
    return when {
        v <= 0 -> "$v 无"
        v <= 2 -> "$v 很弱"
        v <= 4 -> "$v 弱"
        v <= 6 -> "$v 中等"
        v <= 9 -> "$v 强"
        else -> "$v 极强"
    }
}

internal fun uvColor(uvIndex: String?, isBrightBg: Boolean = true): Color {
    if (uvIndex.isNullOrBlank()) return TextDisabled
    val v = uvIndex.toIntOrNull() ?: return TextDisabled
    return when {
        v <= 2 -> if (isBrightBg) HourlyParamColors.UvWeakBright else HourlyParamColors.UvWeakDark
        v <= 4 -> HourlyParamColors.UvLow
        v <= 6 -> HourlyParamColors.UvMedium
        v <= 9 -> HourlyParamColors.UvStrong
        else -> HourlyParamColors.UvVeryStrong
    }
}

/**
 * 气象风向流向箭头 (尖端指向风吹向的方向，气象学标准流向)
 * direction: 气象来向角度 (0°为北风，90°为东风，180°为南风，270°为西风)
 */
@Composable
internal fun WindDirectionArrow(
    direction: Double?,
    modifier: Modifier = Modifier,
    color: Color = TextSecondary
) {
    if (direction == null) return
    val rotation = ((direction + 180.0) % 360.0).toFloat()

    Canvas(modifier = modifier.size(9.dp)) {
        val w = size.width
        val h = size.height
        rotate(degrees = rotation, pivot = Offset(w / 2f, h / 2f)) {
            val path = Path().apply {
                moveTo(w / 2f, 0f)          // 箭头尖端向上 (0°)
                lineTo(w * 0.88f, h)        // 右下翼
                lineTo(w / 2f, h * 0.72f)   // 中心内凹
                lineTo(w * 0.12f, h)        // 左下翼
                close()
            }
            drawPath(path = path, color = color)
        }
    }
}

internal fun gustLabel(speed: Double?): String {
    if (speed == null) return ""
    val level = WeatherUtils.formatWindSpeed(speed)
    if (level == "--") return ""
    return "阵风${level}级"
}


internal val ParamTagShape = SkyPulseDesignSystem.Shapes.extraSmall

@Composable
internal fun HourlyBackToNowBar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thresholdPx = remember(density) {
        with(density) { (BACK_TO_NOW_THRESHOLD_HOURS * HOUR_WIDTH).dp.toPx() }
    }
    val show by remember(thresholdPx) {
        derivedStateOf { scrollState.value > thresholdPx }
    }

    AnimatedVisibility(
        visible = show,
        enter = fadeIn(tween(160)) + expandVertically(tween(180)),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(160)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, end = 16.dp),
            horizontalArrangement = Arrangement.End
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable {
                        scope.launch { scrollState.animateScrollTo(0) }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LucideIcon(
                    name = "chevron-left",
                    contentDescription = null,
                    size = 13.dp,
                    tint = TextSecondary
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "回到现在",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/**
 * 快速滑动（惯性滚动）检测。
 *
 * 速度超过 [FAST_SCROLL_PX_PER_SEC] 时返回 true，调用方据此降级为低成本占位渲染；
 * 停止滚动约 [FAST_SCROLL_SETTLE_MS] 后恢复 false。
 */
@Composable
internal fun rememberFastScrollFlag(scrollState: ScrollState): Boolean {
    var fast by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val holder = remember { ScrollSettleHolder() }

    LaunchedEffect(scrollState) {
        var lastValue = scrollState.value
        var lastNanos = System.nanoTime()
        snapshotFlow { scrollState.value }.collect { value ->
            val now = System.nanoTime()
            val dtMs = (now - lastNanos) / 1_000_000f
            val velocity = if (dtMs > 0.5f) kotlin.math.abs(value - lastValue) / dtMs * 1000f else 0f
            lastValue = value
            lastNanos = now
            if (velocity > FAST_SCROLL_PX_PER_SEC) {
                if (!fast) fast = true
                // 已有恢复协程在跑时不重复启动：避免每个滚动帧都取消/重建协程
                if (holder.job?.isActive != true) {
                    holder.job = scope.launch {
                        delay(FAST_SCROLL_SETTLE_MS)
                        fast = false
                    }
                }
            }
        }
    }
    return fast
}

internal class ScrollSettleHolder {
    var job: kotlinx.coroutines.Job? = null
}

/** 逐小时横向窗口（数据类，结构相等性用于阻断无效重组）。 */
internal data class HourlyWindow(val start: Int, val end: Int)

/** 依据滚动偏移计算需要构建的条目区间（视口 ±2 格缓冲）。 */
internal fun computeHourlyWindow(
    scrollOffsetPx: Float,
    viewportPx: Float,
    itemWidthPx: Float,
    sidePadPx: Float,
    itemCount: Int
): HourlyWindow {
    val firstVisible = ((scrollOffsetPx - sidePadPx) / itemWidthPx).toInt().coerceAtLeast(0)
    val visibleCount = kotlin.math.ceil((viewportPx + itemWidthPx * 4f) / itemWidthPx).toInt()
    return HourlyWindow(
        start = (firstVisible - 2).coerceAtLeast(0),
        end = (firstVisible + visibleCount + 2).coerceAtMost(itemCount)
    )
}

/** 窗口化渲染时的单元格占位（与 LoadingShimmer 同一视觉语言）。 */
@Composable
internal fun HourlyCellPlaceholder(width: Dp, height: Dp = 16.dp) {
    Box(
        modifier = Modifier.width(width).height(height),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.5f)
                .height(height * 0.7f)
                .clip(ParamTagShape)
                .background(Color.White.copy(alpha = 0.12f))
        )
    }
}

internal fun hourlyTimeLabel(temps: List<com.ridgecast.weather.model.HourlyValue>, index: Int): String {
    if (index == 0) return "现在"
    val datetime = temps[index].datetime
    val hour = WeatherUtils.extractHour(datetime)
    if (hour != 0) return WeatherUtils.formatHourShort(datetime)

    val firstDate = temps.firstOrNull { !it.datetime.isNullOrBlank() }?.datetime?.substringBefore("T")
    val date = datetime?.substringBefore("T")
    if (firstDate.isNullOrBlank() || date.isNullOrBlank()) return "明天"

    val dayOffset = runCatching {
        java.time.LocalDate.parse(date).toEpochDay() - java.time.LocalDate.parse(firstDate).toEpochDay()
    }.getOrNull() ?: return "明天"

    return when (dayOffset) {
        1L -> "明天"
        2L -> "后天"
        else -> runCatching {
            val d = java.time.LocalDate.parse(date)
            "${d.monthValue}月${d.dayOfMonth}日"
        }.getOrDefault("明天")
    }
}
