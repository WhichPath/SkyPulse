package com.ridgecast.weather.ui.screen

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ridgecast.weather.model.sortedByPublishTimeDescending
import com.ridgecast.weather.repository.WeatherSettings
import com.ridgecast.weather.ui.components.cards.*
import com.ridgecast.weather.ui.components.glass.*
import com.ridgecast.weather.ui.theme.SkyPulseDesignSystem
import com.ridgecast.weather.ui.theme.TextPrimary
import com.ridgecast.weather.util.WeatherUtils
import com.ridgecast.weather.viewmodel.WeatherUiState

// 预警标题清洗正则：编译一次，避免在 WeatherContentBody 每次重组时重复编译
private val AlertTitleBracketRegex = Regex("\\[.*?\\]")
private val AlertTitleVerbRegex = Regex("^.*(?:\u53D1\u5E03|\u53D8\u66F4|\u89E3\u9664|\u7EE7\u7EED|\u66F4\u65B0)")
private val AlertTitleSuffixRegex = Regex("\u9884\u8B66.*$")

private fun dampedPullOffsetPx(
    progress: Float,
    maxOffsetPx: Float
): Float {
    val clampedProgress = progress.coerceAtLeast(0f)
    if (clampedProgress <= 1f) {
        return maxOffsetPx * 0.72f * clampedProgress
    }

    val extraProgress = (clampedProgress - 1f).coerceAtMost(2f)
    val dampedExtra = 1f - kotlin.math.exp(-extraProgress * 1.35f)
    return (maxOffsetPx * 0.72f + maxOffsetPx * 0.28f * dampedExtra)
        .coerceAtMost(maxOffsetPx)
}

// ==================== Helper Composables ====================

@Composable
internal fun CityDotBar(
    cityCount: Int,
    currentIndex: Int,
    isScrolled: Boolean = false,
    modifier: Modifier = Modifier
) {
    val dotsAlpha = animateFloatAsState(
        targetValue = if (isScrolled) 0f else 1f,
        animationSpec = tween(durationMillis = 200),
        label = "dotsAlpha"
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp)
    ) {
        if (cityCount > 1) {
            val dotColor = TextPrimary.copy(alpha = 0.5f)
            val activeDotColor = TextPrimary
            val dotRadius = 2.5.dp
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 26.dp)
                    .alpha(dotsAlpha.value),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (i in 0 until cityCount) {
                    val isActive = i == currentIndex
                    Canvas(
                        modifier = Modifier
                            .size(dotRadius * 2)
                            .alpha(if (isActive) 1f else 0.5f)
                    ) {
                        drawCircle(
                            color = if (isActive) activeDotColor else dotColor,
                            radius = dotRadius.toPx()
                        )
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterialApi::class)
internal fun WeatherContentBody(
    state: WeatherUiState.Success,
    scrollState: ScrollState,
    settings: WeatherSettings,
    onRefresh: () -> Unit = {},
    onAlertClick: (Int) -> Unit = {},
    showBookmark: Boolean = false,
    isBookmarked: Boolean = false,
    onBookmarkClick: () -> Unit = {},
    onRadarClick: () -> Unit = {}
) {
    val result = state.weather.result
    val realtime = result?.realtime
    val todayTemp = WeatherUtils.todayTemperature(result?.daily)
    val alertContents = remember(result?.alert?.content) {
        result?.alert?.content.orEmpty().sortedByPublishTimeDescending()
    }
    val alerts = alertContents.mapNotNull { content ->
        val title = content.title
            ?.replace(AlertTitleBracketRegex, "")
            ?.replace(AlertTitleVerbRegex, "")
            ?.replace(AlertTitleSuffixRegex, "\u9884\u8B66")
            ?.trim()
        if (!title.isNullOrBlank()) AlertItem(title, content.level) else null
    }

    val haptic = LocalHapticFeedback.current
    // 下拉手势只负责触发刷新；进度统一由顶栏 LocationHeader 的阶段提示表达，
    // 因此这里不锁存 Material 的 refreshing 状态，避免出现两套互相不同步的进度。
    val pullRefreshState = rememberPullRefreshState(
        refreshing = false,
        onRefresh = onRefresh
    )
    val maxPullOffsetPx = with(LocalDensity.current) { 40.dp.toPx() }
    val pullOffsetPx = dampedPullOffsetPx(
        progress = pullRefreshState.progress,
        maxOffsetPx = maxPullOffsetPx
    )
    val displayedPullOffsetPx = remember { Animatable(0f) }

    LaunchedEffect(pullOffsetPx) {
        val currentOffset = displayedPullOffsetPx.value
        if (pullOffsetPx >= currentOffset) {
            displayedPullOffsetPx.snapTo(pullOffsetPx)
        } else {
            displayedPullOffsetPx.animateTo(
                targetValue = pullOffsetPx,
                animationSpec = tween(
                    durationMillis = 260,
                    easing = LinearOutSlowInEasing
                )
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pullRefresh(pullRefreshState)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .verticalScroll(scrollState)
                .graphicsLayer { translationY = displayedPullOffsetPx.value }
        ) {
            val dataIssues = state.weather.dataIssues.orEmpty()
            DataNoticeBanner(issues = dataIssues)

            AlertBannerSlot(alerts = alerts, onClick = { idx ->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onAlertClick(idx)
            }, showBookmark = showBookmark, isBookmarked = isBookmarked, onBookmarkClick = onBookmarkClick)

            CurrentWeather(
                realtime = realtime,
                todayHigh = todayTemp?.max,
                todayLow = todayTemp?.min
            )

            Spacer(modifier = Modifier.height(32.dp))

            val minutelyData = result?.minutely?.precipitation_2h
            val showMinutely = !minutelyData.isNullOrEmpty() && minutelyData.any { it != 0.0 }

            if (settings.showCardMinutely && showMinutely) {
                // 有降水：只显示分钟级降水卡片（卡片头部即 API 返回的描述）。
                // 不再额外渲染一条「未来两小时有降水」的描述面板——同一句话说两遍。
                MinutelyPrecipitationCard(
                    minutely = result?.minutely,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SkyPulseDesignSystem.Spacing.screenHorizontal)
                )
                Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))
            } else {
                // 无降水（或用户关掉了分钟级卡片）：只显示 API 返回的文字描述。
                result?.forecastKeypoint?.let { keypoint ->
                    GlassCard(
                        modifier = Modifier.padding(horizontal = SkyPulseDesignSystem.Spacing.screenHorizontal),
                        radius = SkyPulseDesignSystem.Radius.pill
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = keypoint,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Normal,
                                    letterSpacing = 0.2.sp
                                ),
                                color = TextPrimary.copy(alpha = 0.92f),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))
                }
            }

            HourlyForecastCard(
                hourly = result?.hourly,
                astro = result?.daily?.astro,
                showAqi = settings.showHourlyAqi,
                showUv = settings.showHourlyUv,
                showWind = settings.showHourlyWind,
                showWindGust = settings.showHourlyWindGust,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = SkyPulseDesignSystem.Spacing.screenHorizontal)
            )

            Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))

            DailyForecastCard(
                daily = result?.daily,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = SkyPulseDesignSystem.Spacing.screenHorizontal)
            )

            Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))

            AirQualityDetailCard(
                airQuality = realtime?.air_quality,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = SkyPulseDesignSystem.Spacing.screenHorizontal)
            )

            Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))

            if (settings.showCardDetail) {
                WeatherDetailCards(
                    realtime = realtime,
                    location = state.weather.location,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))
            }

            if (settings.showCardSunriseSunset) {
                SunriseSunsetCard(
                    astro = result?.daily?.astro,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SkyPulseDesignSystem.Spacing.screenHorizontal)
                )
                Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))
                MoonriseMoonsetCard(
                    astro = result?.daily?.astro,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SkyPulseDesignSystem.Spacing.screenHorizontal)
                )
                Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))
            }

            // 台风雷达图预览卡片（免费用户和会员均解锁）
            if (settings.showCardTyphoon) {
                RadarMapCard(
                    onClick = onRadarClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SkyPulseDesignSystem.Spacing.screenHorizontal)
                )
            }

            // 数据来源署名：和风天气官方图形标 + 可点击超链接（合规要求，见 DataSourceAttribution）
            DataSourceAttribution(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 17.dp, bottom = 22.dp),
                textAlpha = 0.55f,
                attributions = realtime?.air_quality?.attributions
            )
            Spacer(modifier = Modifier.height(SkyPulseDesignSystem.Spacing.sectionGap))
        }
    }
}