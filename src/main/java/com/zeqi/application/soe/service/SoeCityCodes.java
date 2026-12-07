package com.zeqi.application.soe.service;

import java.util.*;

/**
 * 央国企平台城市行政区划编码映射（GB/T 2260 6 位地级市码），
 * 同时服务国聘网（000000.{prov}.{city}）与 24365（areaCode={city}）。
 */
public final class SoeCityCodes {

    public record CityCode(String cityName, String provinceCode, String cityCode) {
        public String iguopinDistrictCode() {
            // 直辖市与普通地级市在国聘接口中统一使用 000000.{prov}.{city}
            return "000000." + provinceCode + "." + cityCode;
        }
    }

    private static final Map<String, CityCode> BY_NAME = new LinkedHashMap<>();
    private static final Map<String, String> PROVINCE_NAME_BY_CODE = Map.ofEntries(
            Map.entry("110000", "北京"),
            Map.entry("120000", "天津"),
            Map.entry("130000", "河北"),
            Map.entry("140000", "山西"),
            Map.entry("150000", "内蒙古"),
            Map.entry("210000", "辽宁"),
            Map.entry("220000", "吉林"),
            Map.entry("230000", "黑龙江"),
            Map.entry("310000", "上海"),
            Map.entry("320000", "江苏"),
            Map.entry("330000", "浙江"),
            Map.entry("340000", "安徽"),
            Map.entry("350000", "福建"),
            Map.entry("360000", "江西"),
            Map.entry("370000", "山东"),
            Map.entry("410000", "河南"),
            Map.entry("420000", "湖北"),
            Map.entry("430000", "湖南"),
            Map.entry("440000", "广东"),
            Map.entry("450000", "广西"),
            Map.entry("460000", "海南"),
            Map.entry("500000", "重庆"),
            Map.entry("510000", "四川"),
            Map.entry("520000", "贵州"),
            Map.entry("530000", "云南"),
            Map.entry("540000", "西藏"),
            Map.entry("610000", "陕西"),
            Map.entry("620000", "甘肃"),
            Map.entry("630000", "青海"),
            Map.entry("640000", "宁夏"),
            Map.entry("650000", "新疆")
    );

    static {
        // 直辖市
        add("北京", "110000", "110100");
        add("天津", "120000", "120100");
        add("上海", "310000", "310100");
        add("重庆", "500000", "500100");
        // 河北
        add("石家庄", "130000", "130100");
        add("唐山", "130000", "130200");
        add("保定", "130000", "130600");
        add("廊坊", "130000", "131000");
        // 山西
        add("太原", "140000", "140100");
        add("大同", "140000", "140200");
        // 内蒙古
        add("呼和浩特", "150000", "150100");
        add("包头", "150000", "150200");
        add("鄂尔多斯", "150000", "150600");
        // 辽宁
        add("沈阳", "210000", "210100");
        add("大连", "210000", "210200");
        // 吉林
        add("长春", "220000", "220100");
        add("吉林", "220000", "220200");
        // 黑龙江
        add("哈尔滨", "230000", "230100");
        add("大庆", "230000", "230600");
        // 江苏
        add("南京", "320000", "320100");
        add("无锡", "320000", "320200");
        add("徐州", "320000", "320300");
        add("常州", "320000", "320400");
        add("苏州", "320000", "320500");
        add("南通", "320000", "320600");
        add("扬州", "320000", "321000");
        // 浙江
        add("杭州", "330000", "330100");
        add("宁波", "330000", "330200");
        add("温州", "330000", "330300");
        add("嘉兴", "330000", "330400");
        add("绍兴", "330000", "330600");
        add("金华", "330000", "330700");
        add("台州", "330000", "331000");
        // 安徽
        add("合肥", "340000", "340100");
        add("芜湖", "340000", "340200");
        // 福建
        add("福州", "350000", "350100");
        add("厦门", "350000", "350200");
        add("泉州", "350000", "350500");
        // 江西
        add("南昌", "360000", "360100");
        add("赣州", "360000", "360700");
        // 山东
        add("济南", "370000", "370100");
        add("青岛", "370000", "370200");
        add("烟台", "370000", "370600");
        add("潍坊", "370000", "370700");
        add("济宁", "370000", "370800");
        add("临沂", "370000", "371300");
        // 河南
        add("郑州", "410000", "410100");
        add("洛阳", "410000", "410300");
        // 湖北
        add("武汉", "420000", "420100");
        add("宜昌", "420000", "420500");
        add("襄阳", "420000", "420600");
        // 湖南
        add("长沙", "430000", "430100");
        add("株洲", "430000", "430200");
        // 广东
        add("广州", "440000", "440100");
        add("深圳", "440000", "440300");
        add("珠海", "440000", "440400");
        add("汕头", "440000", "440500");
        add("佛山", "440000", "440600");
        add("江门", "440000", "440700");
        add("湛江", "440000", "440800");
        add("惠州", "440000", "441300");
        add("东莞", "440000", "441900");
        add("中山", "440000", "442000");
        // 广西
        add("南宁", "450000", "450100");
        add("柳州", "450000", "450200");
        add("桂林", "450000", "450300");
        add("梧州", "450000", "450400");
        add("北海", "450000", "450500");
        add("防城港", "450000", "450600");
        add("钦州", "450000", "450700");
        add("玉林", "450000", "450900");
        add("百色", "450000", "451000");
        add("崇左", "450000", "451400");
        // 海南
        add("海口", "460000", "460100");
        add("三亚", "460000", "460200");
        // 四川
        add("成都", "510000", "510100");
        add("绵阳", "510000", "510700");
        add("宜宾", "510000", "511500");
        // 贵州
        add("贵阳", "520000", "520100");
        add("遵义", "520000", "520300");
        // 云南
        add("昆明", "530000", "530100");
        // 西藏
        add("拉萨", "540000", "540100");
        // 陕西
        add("西安", "610000", "610100");
        add("咸阳", "610000", "610400");
        add("榆林", "610000", "610800");
        // 甘肃
        add("兰州", "620000", "620100");
        // 青海
        add("西宁", "630000", "630100");
        // 宁夏
        add("银川", "640000", "640100");
        // 新疆
        add("乌鲁木齐", "650000", "650100");
    }

    private SoeCityCodes() {}

    private static void add(String name, String prov, String city) {
        BY_NAME.put(name, new CityCode(name, prov, city));
    }

    public static Optional<CityCode> resolve(String rawCity) {
        if (rawCity == null || rawCity.isBlank()) return Optional.empty();
        String cleaned = rawCity.trim()
                .replaceAll("(?:市|地区|壮族自治区|自治区|省)$", "")
                .trim();
        if (BY_NAME.containsKey(cleaned)) {
            return Optional.of(BY_NAME.get(cleaned));
        }
        // 支持 "广西-南宁"、"南宁-青秀区" 等分段形式
        for (String part : rawCity.split("[\\s·•/|,，-]+")) {
            String p = part.trim().replaceAll("(?:市|区|县)$", "");
            if (BY_NAME.containsKey(p)) {
                return Optional.of(BY_NAME.get(p));
            }
        }
        return Optional.empty();
    }

    /**
     * 将城市名或省级行政区名解析为标准省级简称（如「南宁」「广西壮族自治区」「南宁-青秀区」均解析为「广西」），
     * 用于自动匹配并默认开启同省国资委公告数据源。
     */
    public static Optional<String> resolveProvinceName(String rawLocation) {
        if (rawLocation == null || rawLocation.isBlank()) return Optional.empty();
        Optional<CityCode> city = resolve(rawLocation);
        if (city.isPresent()) {
            String prov = PROVINCE_NAME_BY_CODE.get(city.get().provinceCode());
            if (prov != null) return Optional.of(prov);
        }
        String cleaned = rawLocation.trim()
                .replaceAll("(?:壮族自治区|回族自治区|维吾尔自治区|自治区|特别行政区|省|市)$", "")
                .trim();
        for (String prov : PROVINCE_NAME_BY_CODE.values()) {
            if (cleaned.equals(prov) || cleaned.startsWith(prov)) {
                return Optional.of(prov);
            }
        }
        return Optional.empty();
    }

    public static List<String> allSupportedCities() {
        return List.copyOf(BY_NAME.keySet());
    }

    public static boolean isNationwide(String city) {
        return city != null && ("全国".equals(city.trim()) || "不限".equals(city.trim()));
    }

    public static List<CityCode> resolveCollectionCities(List<String> requested) {
        if (requested == null || requested.isEmpty() || requested.stream().anyMatch(SoeCityCodes::isNationwide)) {
            return List.of();
        }
        List<CityCode> cities = requested.stream().map(SoeCityCodes::resolve)
                .flatMap(Optional::stream).distinct().toList();
        if (cities.isEmpty()) {
            throw new IllegalArgumentException("未识别到支持的采集城市：" + String.join("、", requested));
        }
        return cities;
    }
}
