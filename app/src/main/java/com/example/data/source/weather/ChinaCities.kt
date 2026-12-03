package com.example.data.source.weather

/**
 * 内置的国内城市表：第一级为直辖市 / 省 / 特别行政区，第二级为城市（含坐标）。
 *
 * ## 为什么内置而不是调地名解析接口
 *
 * 天气接口只认坐标。地名→坐标可以走 Open-Meteo 的 geocoding 接口在线解析，
 * 但那又多一次网络请求，而且断网时城市选择器直接打不开。这里把常用城市的坐标
 * 随包带上：选择器离线可用，选中的「名字 + 坐标」成对存进偏好（见 [WeatherLocation]）。
 *
 * 坐标取城市中心附近的近似 WGS84 经纬度，用于天气查询，不用于精确定位。
 */
data class WeatherCity(
    val name: String,
    val latitude: Double,
    val longitude: Double
)

/** 一个一级行政区（直辖市 / 省 / 特别行政区）及其下辖城市。 */
data class WeatherRegion(
    val level1: String,
    val cities: List<WeatherCity>
)

object ChinaCities {

    /** 搜索命中：所属一级行政区 + 城市。 */
    data class Match(val region: String, val city: WeatherCity)

    val regions: List<WeatherRegion> = listOf(
        WeatherRegion("北京", listOf(WeatherCity("北京", 39.9042, 116.4074))),
        WeatherRegion("上海", listOf(WeatherCity("上海", 31.2304, 121.4737))),
        WeatherRegion("天津", listOf(WeatherCity("天津", 39.0842, 117.2010))),
        WeatherRegion("重庆", listOf(WeatherCity("重庆", 29.5634, 106.5516))),
        WeatherRegion(
            "浙江", listOf(
                WeatherCity("杭州", 30.2741, 120.1551),
                WeatherCity("宁波", 29.8683, 121.5440),
                WeatherCity("温州", 27.9938, 120.6994),
                WeatherCity("嘉兴", 30.7464, 120.7555),
                WeatherCity("绍兴", 30.0303, 120.5802),
                WeatherCity("金华", 29.0792, 119.6474)
            )
        ),
        WeatherRegion(
            "江苏", listOf(
                WeatherCity("南京", 32.0603, 118.7969),
                WeatherCity("苏州", 31.2989, 120.5853),
                WeatherCity("无锡", 31.4912, 120.3119),
                WeatherCity("常州", 31.8112, 119.9741),
                WeatherCity("徐州", 34.2066, 117.2837),
                WeatherCity("南通", 32.0162, 120.8645)
            )
        ),
        WeatherRegion(
            "广东", listOf(
                WeatherCity("广州", 23.1291, 113.2644),
                WeatherCity("深圳", 22.5431, 114.0579),
                WeatherCity("珠海", 22.2710, 113.5767),
                WeatherCity("佛山", 23.0215, 113.1214),
                WeatherCity("东莞", 23.0207, 113.7518),
                WeatherCity("汕头", 23.3535, 116.6822)
            )
        ),
        WeatherRegion(
            "山东", listOf(
                WeatherCity("济南", 36.6512, 117.1201),
                WeatherCity("青岛", 36.0671, 120.3826),
                WeatherCity("烟台", 37.4638, 121.4479),
                WeatherCity("潍坊", 36.7068, 119.1618),
                WeatherCity("淄博", 36.8168, 117.8649)
            )
        ),
        WeatherRegion(
            "四川", listOf(
                WeatherCity("成都", 30.5728, 104.0668),
                WeatherCity("绵阳", 31.4640, 104.6796),
                WeatherCity("德阳", 31.1270, 104.3981),
                WeatherCity("宜宾", 28.7513, 104.6418)
            )
        ),
        WeatherRegion(
            "湖北", listOf(
                WeatherCity("武汉", 30.5928, 114.3055),
                WeatherCity("宜昌", 30.6919, 111.2864),
                WeatherCity("襄阳", 32.0089, 112.1226),
                WeatherCity("黄冈", 30.4534, 114.8713)
            )
        ),
        WeatherRegion(
            "湖南", listOf(
                WeatherCity("长沙", 28.2282, 112.9388),
                WeatherCity("株洲", 27.8290, 113.1338),
                WeatherCity("湘潭", 27.8297, 112.9442),
                WeatherCity("岳阳", 29.3571, 113.1289)
            )
        ),
        WeatherRegion(
            "河南", listOf(
                WeatherCity("郑州", 34.7466, 113.6254),
                WeatherCity("洛阳", 34.6197, 112.4540),
                WeatherCity("开封", 34.7973, 114.3077),
                WeatherCity("新乡", 35.3030, 113.9268)
            )
        ),
        WeatherRegion(
            "河北", listOf(
                WeatherCity("石家庄", 38.0428, 114.5149),
                WeatherCity("唐山", 39.6309, 118.1802),
                WeatherCity("保定", 38.8740, 115.4646),
                WeatherCity("秦皇岛", 39.9354, 119.6005)
            )
        ),
        WeatherRegion(
            "福建", listOf(
                WeatherCity("福州", 26.0745, 119.2965),
                WeatherCity("厦门", 24.4798, 118.0894),
                WeatherCity("泉州", 24.8741, 118.6757),
                WeatherCity("漳州", 24.5130, 117.6470)
            )
        ),
        WeatherRegion(
            "安徽", listOf(
                WeatherCity("合肥", 31.8206, 117.2272),
                WeatherCity("芜湖", 31.3520, 118.4303),
                WeatherCity("蚌埠", 32.9169, 117.3853),
                WeatherCity("马鞍山", 31.6708, 118.5070)
            )
        ),
        WeatherRegion(
            "江西", listOf(
                WeatherCity("南昌", 28.6820, 115.8579),
                WeatherCity("赣州", 25.8311, 114.9350),
                WeatherCity("九江", 29.7051, 116.0023),
                WeatherCity("上饶", 28.4547, 117.9711)
            )
        ),
        WeatherRegion(
            "陕西", listOf(
                WeatherCity("西安", 34.3416, 108.9398),
                WeatherCity("宝鸡", 34.3615, 107.2370),
                WeatherCity("咸阳", 34.3296, 108.7089),
                WeatherCity("渭南", 34.4994, 109.5096)
            )
        ),
        WeatherRegion(
            "山西", listOf(
                WeatherCity("太原", 37.8706, 112.5489),
                WeatherCity("大同", 40.0768, 113.3001),
                WeatherCity("临汾", 36.0880, 111.5190),
                WeatherCity("运城", 35.0267, 110.9981)
            )
        ),
        WeatherRegion(
            "辽宁", listOf(
                WeatherCity("沈阳", 41.8057, 123.4315),
                WeatherCity("大连", 38.9140, 121.6147),
                WeatherCity("鞍山", 41.1070, 122.9945),
                WeatherCity("抚顺", 41.8809, 123.9572)
            )
        ),
        WeatherRegion(
            "吉林", listOf(
                WeatherCity("长春", 43.8171, 125.3235),
                WeatherCity("吉林", 43.8378, 126.5494),
                WeatherCity("四平", 43.1664, 124.3506),
                WeatherCity("延边", 42.8913, 129.5093)
            )
        ),
        WeatherRegion(
            "黑龙江", listOf(
                WeatherCity("哈尔滨", 45.8038, 126.5349),
                WeatherCity("齐齐哈尔", 47.3543, 123.9182),
                WeatherCity("大庆", 46.5876, 125.1037),
                WeatherCity("牡丹江", 44.5522, 129.6325)
            )
        ),
        WeatherRegion(
            "广西", listOf(
                WeatherCity("南宁", 22.8170, 108.3669),
                WeatherCity("柳州", 24.3264, 109.4129),
                WeatherCity("桂林", 25.2736, 110.2900),
                WeatherCity("北海", 21.4811, 109.1198)
            )
        ),
        WeatherRegion(
            "云南", listOf(
                WeatherCity("昆明", 25.0389, 102.7183),
                WeatherCity("大理", 25.5916, 100.2257),
                WeatherCity("丽江", 26.8721, 100.2265),
                WeatherCity("曲靖", 25.4901, 103.7969)
            )
        ),
        WeatherRegion(
            "贵州", listOf(
                WeatherCity("贵阳", 26.6470, 106.6302),
                WeatherCity("遵义", 27.7257, 106.9274),
                WeatherCity("六盘水", 26.5934, 104.8300),
                WeatherCity("安顺", 26.2455, 105.9337)
            )
        ),
        WeatherRegion(
            "甘肃", listOf(
                WeatherCity("兰州", 36.0671, 103.8342),
                WeatherCity("天水", 34.5809, 105.7249),
                WeatherCity("酒泉", 39.7332, 98.4967),
                WeatherCity("嘉峪关", 39.7720, 98.2892)
            )
        ),
        WeatherRegion(
            "海南", listOf(
                WeatherCity("海口", 20.0440, 110.1920),
                WeatherCity("三亚", 18.2528, 109.5119),
                WeatherCity("儋州", 19.5217, 109.5772)
            )
        ),
        WeatherRegion(
            "内蒙古", listOf(
                WeatherCity("呼和浩特", 40.8426, 111.7492),
                WeatherCity("包头", 40.6574, 109.8404),
                WeatherCity("鄂尔多斯", 39.6087, 109.7814),
                WeatherCity("赤峰", 42.2578, 118.8870)
            )
        ),
        WeatherRegion(
            "新疆", listOf(
                WeatherCity("乌鲁木齐", 43.8256, 87.6168),
                WeatherCity("喀什", 39.4704, 75.9898),
                WeatherCity("伊犁", 43.9177, 81.3245),
                WeatherCity("吐鲁番", 42.9513, 89.1895)
            )
        ),
        WeatherRegion(
            "西藏", listOf(
                WeatherCity("拉萨", 29.6520, 91.1721),
                WeatherCity("日喀则", 29.2667, 88.8800),
                WeatherCity("林芝", 29.6484, 94.3624)
            )
        ),
        WeatherRegion(
            "宁夏", listOf(
                WeatherCity("银川", 38.4872, 106.2309),
                WeatherCity("石嘴山", 39.0266, 106.3820),
                WeatherCity("吴忠", 37.9862, 106.1978)
            )
        ),
        WeatherRegion(
            "青海", listOf(
                WeatherCity("西宁", 36.6171, 101.7782),
                WeatherCity("海东", 36.5013, 102.1087),
                WeatherCity("格尔木", 36.4077, 94.9098)
            )
        ),
        WeatherRegion("香港", listOf(WeatherCity("香港", 22.3193, 114.1694))),
        WeatherRegion("澳门", listOf(WeatherCity("澳门", 22.1987, 113.5439))),
        WeatherRegion(
            "台湾", listOf(
                WeatherCity("台北", 25.0330, 121.5654),
                WeatherCity("高雄", 22.6273, 120.3014),
                WeatherCity("台中", 24.1477, 120.6736)
            )
        )
    )

    /**
     * 按城市名或一级行政区名搜索。空查询返回全部城市（按一级行政区分组由界面处理）。
     * 匹配不区分大小写、去掉首尾空白；子串命中即可。
     */
    fun search(query: String): List<Match> {
        val q = query.trim()
        if (q.isEmpty()) {
            return regions.flatMap { region ->
                region.cities.map { Match(region.level1, it) }
            }
        }
        return regions.flatMap { region ->
            region.cities.filter { city ->
                city.name.contains(q, ignoreCase = true) ||
                    region.level1.contains(q, ignoreCase = true)
            }.map { Match(region.level1, it) }
        }
    }

    fun toLocation(match: Match): WeatherLocation =
        WeatherLocation(match.city.name, match.city.latitude, match.city.longitude)
}
