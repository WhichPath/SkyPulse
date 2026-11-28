package com.ridgecast.weather.ui.components.cards

import com.ridgecast.weather.ui.components.glass.*
import com.ridgecast.weather.ui.components.icons.*
import com.ridgecast.weather.ui.components.modals.*

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import com.ridgecast.weather.ui.theme.SkyPulseDesignSystem
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ridgecast.weather.model.RealtimeWeather
import com.ridgecast.weather.ui.theme.TextPrimary
import com.ridgecast.weather.ui.theme.TextSecondary
import com.ridgecast.weather.util.WbgtCalculator
import com.ridgecast.weather.util.WeatherUtils

private data class DetailItem(
    val label: String,
    val value: String,
    val unit: String,
    val error: String = "",
    val iconName: String,
    val iconTint: Color = TextSecondary,
    val iconFillColor: Color = Color.Unspecified,
    val cardBgColor: Color? = null,
    val onClick: (() -> Unit)? = null
)

@Composable
fun WeatherDetailCards(
    realtime: RealtimeWeather?,
    location: List<Double>? = null,
    modifier: Modifier = Modifier
) {
    val explanationController = LocalExplanationController.current

    val wbgtResult = remember(realtime, location) {
        WbgtCalculator.calculate(
            temperature = realtime?.temperature,
            humidity = realtime?.humidity,
            windSpeedKmh = realtime?.wind?.speed,
            pressurePa = realtime?.pressure,
            cloudCover = realtime?.cloudrate,
            latitude = location?.getOrNull(1),
            longitude = location?.getOrNull(0)
        )
    }

    val wbgtValue = if (wbgtResult != null) "%.1f".format(wbgtResult.wbgt) else "--"
    val wbgtError = if (wbgtResult != null) "±${"%.1f".format(wbgtResult.uncertainty)}" else ""
    val wbgtUnit = if (wbgtResult != null) "℃" else ""

    val wbgtRiskColor = when {
        wbgtResult == null -> null
        wbgtResult.wbgt < 21.0 -> WbgtColorGreen
        wbgtResult.wbgt < 25.0 -> WbgtColorYellow
        wbgtResult.wbgt < 28.0 -> WbgtColorOrange
        wbgtResult.wbgt < 31.0 -> WbgtColorRed
        else -> WbgtColorBlack
    }

    val windSpeedLevel = WeatherUtils.windLevelLabel(realtime?.wind?.scale, realtime?.wind?.speed)
    val windDir = WeatherUtils.formatWindDirection(realtime?.wind?.direction)
    val humidity = WeatherUtils.formatHumidity(realtime?.humidity)

    val uvIndex = realtime?.life_index?.ultraviolet?.index ?: "--"
    val uvDesc = realtime?.life_index?.ultraviolet?.desc ?: ""

    val pressureRaw = realtime?.pressure
    val pressureValue = if (pressureRaw != null) "${(pressureRaw / 100).toInt()}" else "--"
    val pressureUnit = "百帕"

    val visRaw = realtime?.visibility
    val visValue = if (visRaw != null) {
        if (visRaw >= 1000) "${"%.1f".format(visRaw / 1000)}" else "${visRaw.toInt()}"
    } else "--"
    val visUnit = "千米"

    val windLevelNum = windSpeedLevel.replace("级", "")
    val windLevel = windLevelNum.toIntOrNull()
    val gustLevel = WeatherUtils.formatWindSpeed(realtime?.wind?.gust).replace("级", "").toIntOrNull()

    val windUnit = if (gustLevel != null && windLevel != null && gustLevel > windLevel) {
        "级 (阵风${gustLevel}级)"
    } else {
        "级"
    }

    val items = listOf(
        DetailItem("紫外线", uvIndex, uvDesc, iconName = "sun"),
        DetailItem(
            label = "湿球黑球温度",
            value = wbgtValue,
            unit = wbgtUnit,
            error = wbgtError,
            iconName = if (wbgtResult != null) "flag" else "thermometer",
            iconTint = wbgtRiskColor ?: TextSecondary,
            iconFillColor = wbgtRiskColor?.copy(alpha = 0.85f) ?: Color.Unspecified,
            cardBgColor = wbgtRiskColor?.copy(alpha = 0.26f),
            onClick = { explanationController.showWbgt(wbgtResult?.wbgt, wbgtResult?.uncertainty) }
        ),
        DetailItem("湿度", humidity, "", iconName = "droplet"),
        DetailItem(windDir, windLevelNum, windUnit, iconName = "wind"),
        DetailItem("气压", pressureValue, pressureUnit, iconName = "gauge"),
        DetailItem("能见度", visValue, visUnit, iconName = "eye")
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items.take(3).forEach { item ->
                DetailSquareCard(
                    iconName = item.iconName,
                    iconTint = item.iconTint,
                    iconFillColor = item.iconFillColor,
                    cardBgColor = item.cardBgColor,
                    label = item.label,
                    value = item.value,
                    error = item.error,
                    unit = item.unit,
                    onClick = item.onClick,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items.drop(3).forEach { item ->
                DetailSquareCard(
                    iconName = item.iconName,
                    iconTint = item.iconTint,
                    iconFillColor = item.iconFillColor,
                    cardBgColor = item.cardBgColor,
                    label = item.label,
                    value = item.value,
                    error = item.error,
                    unit = item.unit,
                    onClick = item.onClick,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun DetailSquareCard(
    iconName: String,
    label: String,
    value: String,
    unit: String = "",
    error: String = "",
    iconTint: Color = TextSecondary,
    iconFillColor: Color = Color.Unspecified,
    cardBgColor: Color? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    // 玻璃面板的 SDF 是 RoundedCornerShape，点击水波纹也必须使用同一形状。
    // 之前这里用 ContinuousCornerShape（超椭圆）clip 包住整张玻璃卡：
    // 超椭圆会把玻璃的外投影/高光一起裁掉，四角与绿色底色的圆角矩形对不上，
    // 出现「绿色底色被多切掉一块 + 底部灰影露出」的错位。
    // 现在把点击层放在玻璃之上单独裁剪，玻璃本身不再被外层 clip 包住，
    // 外投影与高光保持完整，水波纹仍然严格贴合圆角。
    val cardShape = RoundedCornerShape(SkyPulseDesignSystem.Radius.subCard)
    Box(modifier = modifier.aspectRatio(1.22f)) {
        GlassCard(
            modifier = Modifier.fillMaxSize(),
            radius = SkyPulseDesignSystem.Radius.subCard
        ) {
            if (cardBgColor != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(cardBgColor)
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.Center
            ) {
                LucideIcon(
                    name = iconName,
                    contentDescription = label,
                    tint = iconTint,
                    fillColor = iconFillColor,
                    size = 22.dp
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp
                    ),
                    color = TextSecondary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(2.dp))
                if (unit.isNotBlank() || error.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = value,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Medium
                            ),
                            color = TextPrimary,
                        )
                        if (error.isNotBlank()) {
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = error,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 10.sp
                                ),
                                color = TextSecondary,
                                maxLines = 1,
                                modifier = Modifier.padding(bottom = 2.dp)
                            )
                        }
                        if (unit.isNotBlank()) {
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = unit,
                                style = if (error.isNotBlank()) {
                                    MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Medium
                                    )
                                } else {
                                    MaterialTheme.typography.labelMedium.copy(
                                        fontSize = when {
                                            unit.length > 5 -> 9.5.sp
                                            unit.length > 3 -> 10.5.sp
                                            else -> 12.sp
                                        }
                                    )
                                },
                                color = if (error.isNotBlank()) TextPrimary else TextSecondary,
                                maxLines = 1,
                                modifier = if (error.isNotBlank()) Modifier else Modifier.padding(bottom = 2.dp)
                            )
                        }
                    }
                } else {
                    Text(
                        text = value,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Medium
                        ),
                        color = TextPrimary
                    )
                }
            }
        }

        // 点击层：透明覆盖在玻璃之上，只负责水波纹与点击；
        // 单独 clip 到圆角形状，不会裁掉玻璃自身的外投影/高光。
        if (onClick != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(cardShape)
                    .clickable(onClick = onClick)
            )
        }
    }
}
