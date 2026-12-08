package com.zeqi.application.scoring.service;

import java.util.*;

/**
 * M5：跨境/海外国家与地区轻量词表与识别引擎（0-Key）。
 * <p>
 * 用于：
 * 1. GeoLocationService 海外地点快速隔离（不调高德、不污染国内商圈地图）；
 * 2. PreScreenScoringService 海外岗位 location_fit 评分保护（避免仅填国内城市时被误判 26 分）；
 * 3. 外聘网（wpin）及后续跨境平台国家/大洲标准化归类。
 */
public final class OverseasLocationCatalog {

    private OverseasLocationCatalog() {}

    public record RegionEntry(String label, String continent, List<String> aliases) {}

    private static final List<RegionEntry> ENTRIES = List.of(
            // 东南亚
            new RegionEntry("新加坡", "东南亚", List.of("新加坡", "singapore")),
            new RegionEntry("越南", "东南亚", List.of("越南", "河内", "胡志明", "海防", "vietnam", "hanoi", "ho chi minh")),
            new RegionEntry("泰国", "东南亚", List.of("泰国", "曼谷", "清迈", "罗勇", "thailand", "bangkok")),
            new RegionEntry("印尼", "东南亚", List.of("印尼", "印度尼西亚", "雅加达", "苏拉威西", "巴厘岛", "indonesia", "jakarta")),
            new RegionEntry("马来西亚", "东南亚", List.of("马来西亚", "大马", "吉隆坡", "槟城", "新山", "malaysia", "kuala lumpur")),
            new RegionEntry("柬埔寨", "东南亚", List.of("柬埔寨", "金边", "西港", "西哈努克", "cambodia", "phnom penh")),
            new RegionEntry("菲律宾", "东南亚", List.of("菲律宾", "马尼拉", "宿务", "philippines", "manila")),
            new RegionEntry("老挝", "东南亚", List.of("老挝", "万象", "laos", "vientiane")),
            new RegionEntry("缅甸", "东南亚", List.of("缅甸", "仰光", "myanmar")),
            new RegionEntry("文莱", "东南亚", List.of("文莱", "brunei")),
            // 非洲
            new RegionEntry("尼日利亚", "非洲", List.of("尼日利亚", "拉各斯", "阿布贾", "nigeria", "lagos")),
            new RegionEntry("肯尼亚", "非洲", List.of("肯尼亚", "内罗毕", "kenya", "nairobi")),
            new RegionEntry("坦桑尼亚", "非洲", List.of("坦桑尼亚", "达累斯萨拉姆", "tanzania")),
            new RegionEntry("乌干达", "非洲", List.of("乌干达", "坎帕拉", "uganda")),
            new RegionEntry("埃塞俄比亚", "非洲", List.of("埃塞俄比亚", "亚的斯亚贝巴", "ethiopia")),
            new RegionEntry("南非", "非洲", List.of("南非", "约翰内斯堡", "开普敦", "south africa")),
            new RegionEntry("赞比亚", "非洲", List.of("赞比亚", "卢萨卡", "zambia")),
            new RegionEntry("加纳", "非洲", List.of("加纳", "阿克拉", "ghana")),
            new RegionEntry("安哥拉", "非洲", List.of("安哥拉", "罗安达", "angola")),
            new RegionEntry("刚果", "非洲", List.of("刚果", "刚果金", "刚果布", "congo")),
            new RegionEntry("埃及", "非洲", List.of("埃及", "开罗", "egypt", "cairo")),
            new RegionEntry("摩洛哥", "非洲", List.of("摩洛哥", "卡萨布兰卡", "morocco")),
            new RegionEntry("阿尔及利亚", "非洲", List.of("阿尔及利亚", "algeria")),
            new RegionEntry("几内亚", "非洲", List.of("几内亚", "科纳克里", "guinea")),
            new RegionEntry("津巴布韦", "非洲", List.of("津巴布韦", "哈拉雷", "zimbabwe")),
            new RegionEntry("科特迪瓦", "非洲", List.of("科特迪瓦", "阿比让", "cote d'ivoire", "ivory coast")),
            // 中东
            new RegionEntry("阿联酋", "中东", List.of("阿联酋", "迪拜", "阿布扎比", "uae", "dubai", "abu dhabi")),
            new RegionEntry("沙特", "中东", List.of("沙特", "沙特阿拉伯", "利雅得", "吉达", "saudi", "riyadh")),
            new RegionEntry("卡塔尔", "中东", List.of("卡塔尔", "多哈", "qatar", "doha")),
            new RegionEntry("阿曼", "中东", List.of("阿曼", "马斯喀特", "oman")),
            new RegionEntry("科威特", "中东", List.of("科威特", "kuwait")),
            new RegionEntry("伊拉克", "中东", List.of("伊拉克", "巴格达", "巴士拉", "iraq")),
            new RegionEntry("土耳其", "中东", List.of("土耳其", "伊斯坦布尔", "turkey", "istanbul")),
            // 欧洲
            new RegionEntry("德国", "欧洲", List.of("德国", "柏林", "慕尼黑", "法兰克福", "germany", "berlin", "munich")),
            new RegionEntry("英国", "欧洲", List.of("英国", "伦敦", "曼彻斯特", "united kingdom", "london")),
            new RegionEntry("法国", "欧洲", List.of("法国", "巴黎", "france", "paris")),
            new RegionEntry("波兰", "欧洲", List.of("波兰", "华沙", "poland", "warsaw")),
            new RegionEntry("塞尔维亚", "欧洲", List.of("塞尔维亚", "贝尔格莱德", "serbia")),
            new RegionEntry("匈牙利", "欧洲", List.of("匈牙利", "布达佩斯", "hungary")),
            new RegionEntry("西班牙", "欧洲", List.of("西班牙", "马德里", "巴塞罗那", "spain", "madrid")),
            new RegionEntry("意大利", "欧洲", List.of("意大利", "米兰", "罗马", "italy", "milan")),
            new RegionEntry("荷兰", "欧洲", List.of("荷兰", "阿姆斯特丹", "netherlands", "amsterdam")),
            new RegionEntry("瑞士", "欧洲", List.of("瑞士", "苏黎世", "switzerland", "zurich")),
            new RegionEntry("俄罗斯", "欧洲", List.of("俄罗斯", "莫斯科", "圣彼得堡", "russia", "moscow")),
            new RegionEntry("哈萨克斯坦", "中亚", List.of("哈萨克斯坦", "阿拉木图", "阿斯塔纳", "kazakhstan")),
            new RegionEntry("乌兹别克斯坦", "中亚", List.of("乌兹别克斯坦", "塔什干", "uzbekistan")),
            // 美洲
            new RegionEntry("美国", "美洲", List.of("美国", "硅谷", "旧金山", "纽约", "西雅图", "洛杉矶", "united states", "san francisco", "new york", "seattle")),
            new RegionEntry("加拿大", "美洲", List.of("加拿大", "多伦多", "温哥华", "canada", "toronto", "vancouver")),
            new RegionEntry("墨西哥", "美洲", List.of("墨西哥", "蒙特雷", "墨西哥城", "mexico")),
            new RegionEntry("巴西", "美洲", List.of("巴西", "圣保罗", "brazil", "sao paulo")),
            new RegionEntry("智利", "美洲", List.of("智利", "圣地亚哥", "chile")),
            new RegionEntry("秘鲁", "美洲", List.of("秘鲁", "利马", "peru")),
            new RegionEntry("哥伦比亚", "美洲", List.of("哥伦比亚", "波哥大", "colombia")),
            // 日韩澳新
            new RegionEntry("日本", "日韩澳新", List.of("日本", "东京", "大阪", "japan", "tokyo", "osaka")),
            new RegionEntry("韩国", "日韩澳新", List.of("韩国", "首尔", "korea", "seoul")),
            new RegionEntry("澳大利亚", "日韩澳新", List.of("澳大利亚", "澳洲", "悉尼", "墨尔本", "australia", "sydney", "melbourne")),
            new RegionEntry("新西兰", "日韩澳新", List.of("新西兰", "奥克兰", "new zealand", "auckland"))
    );

    private static final List<String> CONTINENT_KEYWORDS = List.of(
            "东南亚", "非洲", "东非", "西非", "北非", "南非", "中东", "欧洲", "西欧", "东欧", "中亚",
            "美洲", "北美", "南美", "拉美", "日韩", "澳新", "大洋洲", "海外", "驻外", "出国", "国外", "境外",
            "overseas", "southeast asia", "africa", "middle east", "europe", "latin america"
    );

    private static final List<String> DOMESTIC_PLACE_SUFFIXES = List.of(
            "城", "园", "花园", "广场", "大厦", "小区", "苑", "路", "街", "大道", "中心", "小镇");

    public static RegionEntry matchRegion(String... texts) {
        if (texts == null) return null;
        for (String text : texts) {
            if (text == null || text.isBlank()) continue;
            String lower = text.trim().toLowerCase(Locale.ROOT);
            for (RegionEntry entry : ENTRIES) {
                if (entry.aliases().stream().anyMatch(alias -> containsAlias(lower, alias))) {
                    return entry;
                }
            }
        }
        return null;
    }

    public static boolean isOverseasLocation(String location, String address) {
        return extractRegionLabel(location, address) != null;
    }

    public static String extractRegionLabel(String location, String address) {
        String explicit = regionLabel(location);
        if (explicit != null || GeoLocationService.isKnownDomesticCity(location)) return explicit;
        return regionLabel(address);
    }

    private static String regionLabel(String text) {
        RegionEntry entry = matchRegion(text);
        if (entry != null) return entry.label();
        if (text == null || text.isBlank()) return null;

        String lower = text.trim().toLowerCase(Locale.ROOT);
        for (String keyword : CONTINENT_KEYWORDS) {
            if (containsContinentKeyword(lower, keyword)) return keyword;
        }
        return null;
    }

    private static boolean containsContinentKeyword(String text, String keyword) {
        int index = text.indexOf(keyword);
        while (index >= 0) {
            int end = index + keyword.length();
            boolean placeName = DOMESTIC_PLACE_SUFFIXES.stream().anyMatch(suffix -> text.startsWith(suffix, end));
            boolean ascii = keyword.charAt(0) < 128;
            boolean word = !ascii || (index == 0 || !Character.isLetterOrDigit(text.charAt(index - 1)))
                    && (end == text.length() || !Character.isLetterOrDigit(text.charAt(end)));
            if (!placeName && word) return true;
            index = text.indexOf(keyword, end);
        }
        return false;
    }

    public static String extractContinent(String location, String address) {
        String label = extractRegionLabel(location, address);
        if (label == null) return null;
        RegionEntry entry = matchRegion(label);
        if (entry != null) return entry.continent();
        return switch (label) {
            case "东南亚", "southeast asia" -> "东南亚";
            case "非洲", "东非", "西非", "北非", "南非", "africa" -> "非洲";
            case "中东", "middle east" -> "中东";
            case "欧洲", "西欧", "东欧", "europe" -> "欧洲";
            case "美洲", "北美", "南美", "拉美", "latin america" -> "美洲";
            case "中亚" -> "中亚";
            case "日韩", "澳新", "大洋洲" -> "日韩澳新";
            default -> "海外";
        };
    }

    /**
     * 判断用户求职意向（常驻地 / 意向商圈 / 目标岗位）是否与海外岗位地点匹配或包含海外/驻外意向。
     */
    public static boolean matchesUserOverseasIntent(
            String jobLocation,
            String jobAddress,
            String homeCity,
            List<String> preferredDistricts,
            List<String> targetRoles
    ) {
        StringBuilder userIntent = new StringBuilder();
        if (homeCity != null) userIntent.append(' ').append(homeCity);
        if (preferredDistricts != null) {
            for (String d : preferredDistricts) {
                if (d != null) userIntent.append(' ').append(d);
            }
        }
        if (targetRoles != null) {
            for (String r : targetRoles) {
                if (r != null) userIntent.append(' ').append(r);
            }
        }
        String intentLower = userIntent.toString().toLowerCase(Locale.ROOT);
        if (intentLower.isBlank()) return false;

        RegionEntry jobEntry = matchRegion(extractRegionLabel(jobLocation, jobAddress));
        if (jobEntry != null) {
            for (String alias : jobEntry.aliases()) {
                if (containsAlias(intentLower, alias)) return true;
            }
            if (containsAlias(intentLower, jobEntry.continent())) return true;
        }
        String continent = extractContinent(jobLocation, jobAddress);
        if (continent != null && containsAlias(intentLower, continent)) {
            return true;
        }
        return intentLower.contains("海外")
                || intentLower.contains("驻外")
                || intentLower.contains("出国")
                || intentLower.contains("全球")
                || intentLower.contains("overseas");
    }

    public static List<String> listContinentFilters() {
        return List.of("东南亚", "非洲", "中东", "欧洲", "美洲", "中亚", "日韩澳新");
    }

    private static boolean containsAlias(String haystackLower, String rawAlias) {
        if (haystackLower == null || haystackLower.isEmpty() || rawAlias == null || rawAlias.isEmpty()) {
            return false;
        }
        String alias = rawAlias.toLowerCase(Locale.ROOT);
        boolean pureAscii = alias.chars().allMatch(c -> c < 128);
        if (!pureAscii) {
            return haystackLower.contains(alias);
        }
        int idx = haystackLower.indexOf(alias);
        while (idx >= 0) {
            boolean leftOk = idx == 0 || !Character.isLetterOrDigit(haystackLower.charAt(idx - 1));
            int end = idx + alias.length();
            boolean rightOk = end >= haystackLower.length() || !Character.isLetterOrDigit(haystackLower.charAt(end));
            if (leftOk && rightOk) return true;
            idx = haystackLower.indexOf(alias, idx + 1);
        }
        return false;
    }
}
