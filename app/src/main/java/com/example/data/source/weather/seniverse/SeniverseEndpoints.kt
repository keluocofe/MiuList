package com.example.data.source.weather.seniverse

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 心知天气（静态托管方案）的远程端点、网络配置与新鲜度阈值的唯一出处。
 *
 * ## 为什么不直连心知天气
 *
 * 直连心知天气需要拿私钥签名，私钥会明文编译进 APK，任何人拿到都能提取盗用额度。
 * 现采用静态托管方案：
 * 1. 由 GitHub Actions 定时任务在云端读取环境变量 `SENIVERSE_KEY`，拉取心知天气后更新 `weather.json`；
 * 2. 客户端只拉取公开的 `weather.json`（支持 Gitee / GitHub 代理 / GitHub 原生多镜像回退）；
 * 3. 客户端**没有任何密钥**，零安全风险、零被刷配额风险。
 *
 * 天气本体走心知（地面观测），空气质量走 Open-Meteo，两者在托管文件里拼好。
 */
object SeniverseEndpoints {

    /**
     * 一份托管文件「够新」的门槛：**3 小时**。
     *
     * 上游调度目标是「`weather.json` 的年龄 ≤ 3 小时」，看门狗工作流每 30 分钟查一次，
     * 超过 3 小时就补跑一次同步。这里只决定**要不要继续试下一个镜像**。
     */
    const val FRESH_FILE_WINDOW_MILLIS: Long = 3L * 60L * 60L * 1000L

    /**
     * 「再去找一份更新的」这件事**最多花多久**：**3 秒**。
     *
     * 不设上限的话，三个镜像挨个走完（每个 5 秒连接 + 8 秒读取），冷启动实测能到
     * 20 秒以上——天气块这种次要信息不该拖慢整屏。预算从拿到第一份今天的文件那一刻开始走。
     */
    const val SEARCH_BUDGET_MILLIS: Long = 3L * 1000L

    /**
     * 静态天气数据的托管地址，逐个镜像回退。
     *
     * **顺序按「国内能直连」排，不按「离源近」排**；但顺序不决定「谁被采纳」——
     * 采纳的是 `lastUpdated` 最大的那份（见 [FRESH_FILE_WINDOW_MILLIS]）。
     * 排在最后的 raw.githubusercontent 仍要留着：它在墙外网络上反而最稳。
     */
    val REMOTE_URLS: List<String> = listOf(
        "https://gitee.com/zjuchenqianyu/MiuList/raw/main/weather.json",
        "https://ghproxy.net/https://raw.githubusercontent.com/chenqianyu486-sys/MiuList/main/weather.json",
        "https://raw.githubusercontent.com/chenqianyu486-sys/MiuList/main/weather.json"
    )

    /**
     * 超时**按「这份文件有多小」定**：文件只有几百字节，连不上时多等毫无意义。
     * 5 秒连接够覆盖正常网络（Gitee 实测 0.4s、ghproxy 1.5s），8 秒读取够慢网一把。
     */
    fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
}
