# 心知天气（Seniverse）客户端模块

本目录是天气模块里**心知天气这一条数据源**的全部客户端代码，独立成包，便于以后整体替换或新增其它数据源。

## 链路一览

```
CI（scripts/sync_weather.py，服务端持有 SENIVERSE_KEY）
  ├─ 心知 v3 天气：https://api.seniverse.com/v3/weather/daily.json   （温度 / 天气现象，地面观测）
  └─ Open-Meteo：https://air-quality-api.open-meteo.com/v1/air-quality （AQI，无需 key）
        │  拼装成 weather.json（国标 AQI + 美国 AQI 两套口径）
        ▼
三个公开镜像回退（Gitee → ghproxy → raw.githubusercontent）
        │  客户端只拉公开文件，不含任何密钥
        ▼
本包：SeniverseApiClient → SeniverseWeatherSource → WeatherService → UI
```

## 文件职责

| 文件 | 职责 |
|---|---|
| `SeniverseEndpoints.kt` | 托管镜像列表、连接/读取超时、新鲜度阈值（3h 够新窗口、3s 找更新预算）的唯一出处 |
| `StaticWeatherDto.kt` | `weather.json` 的 Moshi 数据模型（含两套 AQI 字段与口径标记） |
| `SeniverseApiClient.kt` | 纯网络层：对单个镜像发一次 GET，归类成 `WeatherFetch`（空内容 / 非 2xx / 异常），不含业务挑选逻辑 |
| `SeniverseWeatherSource.kt` | `WeatherSource` 实现：镜像回退编排、今天校验、新旧比较、DTO → `DailyWeather` 映射 |

父包 `com.example.data.source.weather` 放与上游无关的共用部分：
`WeatherSource` 接口、`WeatherLocation`、`DailyWeather`、`WeatherCache`、`WeatherService`（决策层）、`AqiStandard`、`WeatherSupport`（日期 / 错误文案工具）。

## 为什么不客户端直连心知

直连心知需要私钥签名，私钥会明文编译进 APK，任何人拿到都能提取盗用额度。
因此采用静态托管：密钥只存在 CI 环境变量里，客户端只拉公开的 `weather.json`，零密钥、零被刷配额风险。

> 类名里的 Seniverse 只对**天气本体**成立；空气质量是同一份文件里拼好的另一个字段（来自 Open-Meteo）。

## 换源怎么做

决策层 `WeatherService` 只依赖父包的 `WeatherSource` 接口。新增一个数据源（例如和风天气、Open-Meteo 直连）：

1. 在 `weather/` 下新建子包；
2. 实现 `WeatherSource`（`fetchToday / parseToday / fetchAirQuality / parseAirQuality`）；
3. 在 `AppContainer` 装配处把 `source = ...` 换掉即可，`WeatherService` 与 UI 层不用改。

## 测试

- 离线单测：`app/src/test/java/com/example/data/source/weather/SeniverseWeatherSourceTest.kt`
- 真联网镜像测试（默认跳过）：`HostedWeatherLiveTest.kt`
- 服务端拼装口径：`scripts/sync_weather.py`、`scripts/test_sync_weather.py`
