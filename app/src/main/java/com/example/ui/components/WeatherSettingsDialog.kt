package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.WeatherSourceKind
import com.example.data.source.weather.AqiStandard
import com.example.data.source.weather.ChinaCities
import com.example.data.source.weather.WeatherLocation
import com.example.ui.screens.AqiStandardButtons
import com.example.ui.theme.LimeGreenTileFaint
import com.example.ui.theme.TextSecondary

/**
 * 「天气」设置弹层。
 *
 * 设置页原来那颗独立的「空气质量 AQI」行删掉后，三样天气相关的配置收在这里：
 *
 * 1. **AQI 口径**：国标 / 美国（两套数都在托管文件里，只换显示，不联网）；
 * 2. **天气源**：托管心知（地面观测）/ Open-Meteo 直连（数值模式）；
 * 3. **所在城市**：内置国内城市两级表（直辖市 / 省 → 市），支持按城市或省名搜索。
 */
@Composable
fun WeatherSettingsDialog(
    aqiStandard: AqiStandard,
    onAqiStandardChange: (AqiStandard) -> Unit,
    sourceKind: WeatherSourceKind,
    onSourceKindChange: (WeatherSourceKind) -> Unit,
    location: WeatherLocation,
    onCityChange: (WeatherLocation) -> Unit,
    onDismiss: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(query) { ChinaCities.search(query) }

    GlassOverlayHost(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "天气",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .testTag("weather_settings_content")
            ) {
                // 1. AQI 口径
                SectionLabel("空气质量标准")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    AqiStandardButtons(
                        standard = aqiStandard,
                        onStandardChange = onAqiStandardChange
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 2. 天气源
                SectionLabel("天气源")
                SourceRow(
                    kind = WeatherSourceKind.HOSTED_SENIVERSE,
                    description = "云端合成的地面观测天气，含两套 AQI",
                    selected = sourceKind == WeatherSourceKind.HOSTED_SENIVERSE,
                    onClick = { onSourceKindChange(WeatherSourceKind.HOSTED_SENIVERSE) }
                )
                Spacer(modifier = Modifier.height(8.dp))
                SourceRow(
                    kind = WeatherSourceKind.OPEN_METEO,
                    description = "直连 Open-Meteo 数值模式，仅美国口径 AQI",
                    selected = sourceKind == WeatherSourceKind.OPEN_METEO,
                    onClick = { onSourceKindChange(WeatherSourceKind.OPEN_METEO) }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // 3. 所在城市
                SectionLabel("所在城市")
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text("搜索城市 / 省份") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("weather_city_search")
                )
                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (matches.isEmpty()) {
                        Text(
                            text = "没有匹配的城市",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            modifier = Modifier.padding(vertical = 10.dp)
                        )
                    } else {
                        matches.forEach { match ->
                            val selected = match.city.name == location.name
                            CityRow(
                                region = match.region,
                                cityName = match.city.name,
                                selected = selected,
                                onClick = { onCityChange(ChinaCities.toLocation(match)) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.testTag("weather_settings_done_button")
            ) {
                Text(
                    "完成",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextSecondary,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
    )
}

@Composable
private fun SourceRow(
    kind: WeatherSourceKind,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .testTag("weather_source_${kind.name.lowercase()}")
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(LimeGreenTileFaint),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Cloud,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = kind.label,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = "已选中",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun CityRow(
    region: String,
    cityName: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .testTag("weather_city_${cityName}")
            .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(LimeGreenTileFaint),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Place,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = cityName,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = region,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = "已选中",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
