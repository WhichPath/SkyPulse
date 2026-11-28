package com.ridgecast.weather.ui.components.cards

import com.ridgecast.weather.ui.components.icons.*

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ridgecast.weather.model.City
import com.ridgecast.weather.model.WeatherResponse
import com.ridgecast.weather.ui.theme.LocalSecondaryPageTheme
import com.ridgecast.weather.ui.theme.SkyPulseDesignSystem
import com.ridgecast.weather.util.WeatherFamily
import com.ridgecast.weather.util.WeatherUtils
import com.ridgecast.weather.util.classifyWeather
import com.ridgecast.weather.util.resolvedAqi
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SwipeableCityListRow(
    city: City,
    weather: WeatherResponse?,
    isCurrentLocation: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val deleteButtonWidth = 80.dp
    val deleteButtonWidthPx = with(LocalDensity.current) { deleteButtonWidth.toPx() }
    var offsetX by remember { mutableFloatStateOf(0f) }
    val animatedOffsetX by animateFloatAsState(
        targetValue = offsetX,
        animationSpec = spring(),
        label = "swipeOffset"
    )

    val skycon = weather?.result?.realtime?.skycon
    val isDay = WeatherUtils.isCurrentlyDay(weather?.result?.daily)
    val gradientColors = getCityCardGradient(skycon, isDay)

    Box(modifier = modifier.fillMaxWidth()) {
        // Delete button layer
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(SkyPulseDesignSystem.Shapes.cityCard)
                .background(Color(0xFFFF3B30)),
            contentAlignment = Alignment.CenterEnd
        ) {
            IconButton(
                onClick = { onDelete(); offsetX = 0f },
                modifier = Modifier.padding(end = 16.dp)
            ) {
                LucideIcon(
                    name = "trash-2",
                    contentDescription = "删除",
                    tint = Color.White,
                    size = 24.dp
                )
            }
        }

        // City card with weather gradient
        Box(
            modifier = Modifier
                .offset { IntOffset(animatedOffsetX.roundToInt(), 0) }
                .fillMaxWidth()
                
                .pointerInput(isCurrentLocation) {
                    if (isCurrentLocation) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            offsetX = if (offsetX < -deleteButtonWidthPx / 2) -deleteButtonWidthPx else 0f
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            val newOffset = offsetX + dragAmount
                            offsetX = newOffset.coerceIn(-deleteButtonWidthPx, 0f)
                        }
                    )
                }
                .clip(SkyPulseDesignSystem.Shapes.cityCard)
                .background(
                    Brush.linearGradient(colors = gradientColors)
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick
                )
                .padding(
                    horizontal = SkyPulseDesignSystem.Spacing.homeHorizontal,
                    vertical = SkyPulseDesignSystem.Spacing.contentGap
                )
        ) {
            Column(
                modifier = Modifier.align(Alignment.TopStart)
            ) {
                // Row 1: city name (left) + temperature (right)
                val nameStyle = TextStyle(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isCurrentLocation) {
                        LucideIcon(
                            name = "map-pin",
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.85f),
                            size = 16.dp
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    BoxWithConstraints(
                        modifier = Modifier.fillMaxWidth(0.65f)
                    ) {
                        val textMeasurer = rememberTextMeasurer()
                        val containerWidthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
                        val overflows = remember(city.name, containerWidthPx) {
                            textMeasurer.measure(text = city.name, style = nameStyle)
                                .size.width > containerWidthPx
                        }
                        Box(
                            modifier = Modifier.then(
                                if (overflows) Modifier.fadingEdge() else Modifier
                            )
                        ) {
                            Text(
                                text = city.name,
                                style = nameStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.basicMarquee()
                            )
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = if (weather != null) "${WeatherUtils.formatTemperature(weather.result?.realtime?.temperature)}" else "--",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Row 2: air quality (left) + weather description (right)
                val aqiValue = weather?.result?.realtime?.air_quality?.resolvedAqi()
                val aqiDesc = aqiValue?.let {
                    when {
                        it <= 50 -> null
                        it <= 100 -> "中等"
                        it <= 150 -> "轻度不健康"
                        it <= 200 -> "不健康"
                        it <= 300 -> "重度不健康"
                        else -> "危险"
                    }
                }
                val aqiText = when {
                    aqiValue != null && aqiDesc != null -> "空气 $aqiDesc $aqiValue"
                    aqiValue != null -> "空气 $aqiValue"
                    else -> "--"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = aqiText,
                        fontSize = 15.sp,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                    val weatherDesc = weather?.result?.realtime?.skycon?.let { WeatherUtils.getWeatherInfo(it).description } ?: "--"
                    Text(
                        text = weatherDesc,
                        fontSize = 15.sp,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            }
        }
    }
}

@Composable
fun CitySearchResultRow(
    name: String,
    district: String,
    isApproximateCenter: Boolean = false,
    drillDownQuery: String? = null,
    onClick: () -> Unit,
    onInfoClick: (() -> Unit)? = null,
    onDrillDown: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val page = LocalSecondaryPageTheme.current
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                color = page.textPrimary
            )
            if (isApproximateCenter) {
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(
                    onClick = { onInfoClick?.invoke() },
                    modifier = Modifier.size(20.dp)
                ) {
                    LucideIcon(
                        name = "circle-alert",
                        contentDescription = "定位精度说明",
                        size = 16.dp,
                        tint = page.textSecondary
                    )
                }
            }
            if (district.isNotBlank()) {
                Text(
                    text = "，",
                    style = MaterialTheme.typography.bodyLarge,
                    color = page.textSecondary
                )
                Text(
                    text = district,
                    style = MaterialTheme.typography.bodyLarge,
                    color = page.textSecondary
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (drillDownQuery != null && onDrillDown != null) {
                TextButton(onClick = { onDrillDown(drillDownQuery) }) {
                    Text(
                        text = "下辖",
                        color = page.accentBlue,
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}

private fun getCityCardGradient(skycon: String?, isDay: Boolean): List<Color> {
    return when (classifyWeather(skycon)) {
        WeatherFamily.Clear, WeatherFamily.Unknown -> listOf(Color(0xFF4A90D9), Color(0xFF87CEEB))
        WeatherFamily.PartlyCloudy -> listOf(Color(0xFF5B9BD5), Color(0xFF8BB8E0))
        WeatherFamily.Cloudy -> if (isDay) listOf(Color(0xFF6B7F8F), Color(0xFF8A9EAF)) else listOf(Color(0xFF8A9EB5), Color(0xFFA8B8C8))
        WeatherFamily.Thunder -> listOf(Color(0xFF39424F), Color(0xFF525E70))
        WeatherFamily.Rain, WeatherFamily.Hail -> listOf(Color(0xFF556070), Color(0xFF7A8FA0))
        WeatherFamily.Snow, WeatherFamily.Sleet -> listOf(Color(0xFF7A94AA), Color(0xFF8EA5B8))
        WeatherFamily.Haze -> listOf(Color(0xFF8A7B6E), Color(0xFFAA9B90))
        WeatherFamily.Wind -> listOf(Color(0xFF3E7F77), Color(0xFF4A8F87))
    }
}

private fun Modifier.fadingEdge(): Modifier =
    this.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent,
                    0.08f to Color.Black,
                    0.92f to Color.Black,
                    1f to Color.Transparent
                ),
                blendMode = BlendMode.DstIn
            )
        }
