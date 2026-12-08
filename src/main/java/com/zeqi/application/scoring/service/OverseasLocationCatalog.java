package com.zeqi.application.scoring.service;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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
            new RegionEntry("东帝汶", "东南亚", List.of("东帝汶", "timor-leste")),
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
            new RegionEntry("刚果", "非洲", List.of("刚果", "刚果金", "刚果(金)", "刚果（金）", "刚果布", "刚果(布)", "刚果（布）", "congo")),
            new RegionEntry("埃及", "非洲", List.of("埃及", "开罗", "egypt", "cairo")),
            new RegionEntry("摩洛哥", "非洲", List.of("摩洛哥", "卡萨布兰卡", "morocco")),
            new RegionEntry("阿尔及利亚", "非洲", List.of("阿尔及利亚", "algeria")),
            new RegionEntry("几内亚", "非洲", List.of("几内亚", "科纳克里", "guinea")),
            new RegionEntry("几内亚比绍", "非洲", List.of("几内亚比绍", "guinea-bissau", "guinea bissau")),
            new RegionEntry("津巴布韦", "非洲", List.of("津巴布韦", "哈拉雷", "zimbabwe")),
            new RegionEntry("科特迪瓦", "非洲", List.of("科特迪瓦", "阿比让", "cote d'ivoire", "ivory coast")),
            new RegionEntry("卢旺达", "非洲", List.of("卢旺达", "基加利", "rwanda", "kigali")),
            new RegionEntry("喀麦隆", "非洲", List.of("喀麦隆", "杜阿拉", "雅温得", "cameroon")),
            new RegionEntry("塞内加尔", "非洲", List.of("塞内加尔", "达喀尔", "senegal")),
            new RegionEntry("莫桑比克", "非洲", List.of("莫桑比克", "马普托", "mozambique")),
            new RegionEntry("纳米比亚", "非洲", List.of("纳米比亚", "温得和克", "namibia")),
            new RegionEntry("博茨瓦纳", "非洲", List.of("博茨瓦纳", "哈博罗内", "botswana")),
            new RegionEntry("马达加斯加", "非洲", List.of("马达加斯加", "madagascar")),
            new RegionEntry("乍得", "非洲", List.of("乍得", "恩贾梅纳", "chad")),
            new RegionEntry("贝宁", "非洲", List.of("贝宁", "科托努", "benin")),
            new RegionEntry("苏丹", "非洲", List.of("苏丹", "喀土穆", "sudan")),
            new RegionEntry("南苏丹", "非洲", List.of("南苏丹", "朱巴", "south sudan")),
            new RegionEntry("利比亚", "非洲", List.of("利比亚", "的黎波里", "libya")),
            new RegionEntry("多哥", "非洲", List.of("多哥", "洛美", "togo")),
            new RegionEntry("马里", "非洲", List.of("马里", "巴马科", "mali")),
            new RegionEntry("索马里", "非洲", List.of("索马里", "摩加迪沙", "somalia")),
            new RegionEntry("布基纳法索", "非洲", List.of("布基纳法索", "burkina faso")),
            new RegionEntry("马拉维", "非洲", List.of("马拉维", "malawi")),
            new RegionEntry("塞拉利昂", "非洲", List.of("塞拉利昂", "sierra leone")),
            new RegionEntry("吉布提", "非洲", List.of("吉布提", "djibouti")),
            new RegionEntry("尼日尔", "非洲", List.of("尼日尔", "niger")),
            new RegionEntry("毛里塔尼亚", "非洲", List.of("毛里塔尼亚", "mauritania")),
            new RegionEntry("加蓬", "非洲", List.of("加蓬", "gabon")),
            new RegionEntry("赤道几内亚", "非洲", List.of("赤道几内亚", "equatorial guinea")),
            new RegionEntry("突尼斯", "非洲", List.of("突尼斯", "tunisia")),
            new RegionEntry("利比里亚", "非洲", List.of("利比里亚", "liberia")),
            new RegionEntry("布隆迪", "非洲", List.of("布隆迪", "burundi")),
            // 中东与南亚
            new RegionEntry("阿联酋", "中东", List.of("阿联酋", "迪拜", "阿布扎比", "uae", "dubai", "abu dhabi")),
            new RegionEntry("沙特", "中东", List.of("沙特", "沙特阿拉伯", "利雅得", "吉达", "saudi", "riyadh")),
            new RegionEntry("卡塔尔", "中东", List.of("卡塔尔", "多哈", "qatar", "doha")),
            new RegionEntry("阿曼", "中东", List.of("阿曼", "马斯喀特", "oman")),
            new RegionEntry("科威特", "中东", List.of("科威特", "kuwait")),
            new RegionEntry("伊拉克", "中东", List.of("伊拉克", "巴格达", "巴士拉", "iraq")),
            new RegionEntry("土耳其", "中东", List.of("土耳其", "伊斯坦布尔", "turkey", "istanbul")),
            new RegionEntry("伊朗", "中东", List.of("伊朗", "德黑兰", "iran")),
            new RegionEntry("以色列", "中东", List.of("以色列", "特拉维夫", "israel")),
            new RegionEntry("约旦", "中东", List.of("约旦", "安曼", "jordan")),
            new RegionEntry("巴林", "中东", List.of("巴林", "bahrain")),
            new RegionEntry("巴基斯坦", "南亚", List.of("巴基斯坦", "伊斯兰堡", "卡拉奇", "拉合尔", "pakistan")),
            new RegionEntry("孟加拉", "南亚", List.of("孟加拉", "孟加拉国", "达卡", "bangladesh")),
            new RegionEntry("斯里兰卡", "南亚", List.of("斯里兰卡", "科伦坡", "sri lanka")),
            new RegionEntry("印度", "南亚", List.of("印度", "新德里", "孟买", "班加罗尔", "india")),
            new RegionEntry("尼泊尔", "南亚", List.of("尼泊尔", "加德满都", "nepal")),
            // 欧洲与中亚
            new RegionEntry("德国", "欧洲", List.of("德国", "柏林", "慕尼黑", "法兰克福", "germany", "berlin", "munich")),
            new RegionEntry("英国", "欧洲", List.of("英国", "伦敦", "曼彻斯特", "united kingdom", "london")),
            new RegionEntry("法国", "欧洲", List.of("法国", "巴黎", "france", "paris")),
            new RegionEntry("波兰", "欧洲", List.of("波兰", "华沙", "poland", "warsaw")),
            new RegionEntry("塞尔维亚", "欧洲", List.of("塞尔维亚", "贝尔格莱德", "serbia")),
            new RegionEntry("北马其顿", "欧洲", List.of("北马其顿", "马其顿", "north macedonia", "macedonia")),
            new RegionEntry("匈牙利", "欧洲", List.of("匈牙利", "布达佩斯", "hungary")),
            new RegionEntry("西班牙", "欧洲", List.of("西班牙", "马德里", "巴塞罗那", "spain", "madrid")),
            new RegionEntry("意大利", "欧洲", List.of("意大利", "米兰", "罗马", "italy", "milan")),
            new RegionEntry("荷兰", "欧洲", List.of("荷兰", "阿姆斯特丹", "netherlands", "amsterdam")),
            new RegionEntry("瑞士", "欧洲", List.of("瑞士", "苏黎世", "switzerland", "zurich")),
            new RegionEntry("俄罗斯", "欧洲", List.of("俄罗斯", "莫斯科", "圣彼得堡", "russia", "moscow")),
            new RegionEntry("希腊", "欧洲", List.of("希腊", "雅典", "greece")),
            new RegionEntry("捷克", "欧洲", List.of("捷克", "布拉格", "czech")),
            new RegionEntry("罗马尼亚", "欧洲", List.of("罗马尼亚", "romania")),
            new RegionEntry("葡萄牙", "欧洲", List.of("葡萄牙", "里斯本", "portugal")),
            new RegionEntry("比利时", "欧洲", List.of("比利时", "布鲁塞尔", "belgium")),
            new RegionEntry("瑞典", "欧洲", List.of("瑞典", "斯德哥尔摩", "sweden")),
            new RegionEntry("挪威", "欧洲", List.of("挪威", "奥斯陆", "norway")),
            new RegionEntry("奥地利", "欧洲", List.of("奥地利", "维也纳", "austria")),
            new RegionEntry("爱尔兰", "欧洲", List.of("爱尔兰", "都柏林", "ireland")),
            new RegionEntry("哈萨克斯坦", "中亚", List.of("哈萨克斯坦", "阿拉木图", "阿斯塔纳", "kazakhstan")),
            new RegionEntry("乌兹别克斯坦", "中亚", List.of("乌兹别克斯坦", "塔什干", "uzbekistan")),
            new RegionEntry("吉尔吉斯斯坦", "中亚", List.of("吉尔吉斯斯坦", "比什凯克", "kyrgyzstan")),
            new RegionEntry("塔吉克斯坦", "中亚", List.of("塔吉克斯坦", "tajikistan")),
            new RegionEntry("土库曼斯坦", "中亚", List.of("土库曼斯坦", "turkmenistan")),
            new RegionEntry("阿塞拜疆", "中亚", List.of("阿塞拜疆", "azerbaijan")),
            new RegionEntry("格鲁吉亚", "中亚", List.of("格鲁吉亚", "georgia")),
            new RegionEntry("蒙古", "中亚", List.of("蒙古", "蒙古国", "乌兰巴托", "mongolia")),
            // 美洲
            new RegionEntry("美国", "美洲", List.of("美国", "硅谷", "旧金山", "纽约", "西雅图", "洛杉矶", "united states", "san francisco", "new york", "seattle")),
            new RegionEntry("加拿大", "美洲", List.of("加拿大", "多伦多", "温哥华", "canada", "toronto", "vancouver")),
            new RegionEntry("墨西哥", "美洲", List.of("墨西哥", "蒙特雷", "墨西哥城", "mexico")),
            new RegionEntry("巴西", "美洲", List.of("巴西", "圣保罗", "brazil", "sao paulo")),
            new RegionEntry("智利", "美洲", List.of("智利", "圣地亚哥", "chile")),
            new RegionEntry("秘鲁", "美洲", List.of("秘鲁", "利马", "peru")),
            new RegionEntry("哥伦比亚", "美洲", List.of("哥伦比亚", "波哥大", "colombia")),
            new RegionEntry("阿根廷", "美洲", List.of("阿根廷", "布宜诺斯艾利斯", "argentina")),
            new RegionEntry("厄瓜多尔", "美洲", List.of("厄瓜多尔", "基多", "ecuador")),
            new RegionEntry("巴拿马", "美洲", List.of("巴拿马", "panama")),
            new RegionEntry("圭亚那", "美洲", List.of("圭亚那", "guyana")),
            // 日韩澳新与大洋洲
            new RegionEntry("日本", "日韩澳新", List.of("日本", "东京", "大阪", "japan", "tokyo", "osaka")),
            new RegionEntry("韩国", "日韩澳新", List.of("韩国", "首尔", "korea", "seoul")),
            new RegionEntry("澳大利亚", "日韩澳新", List.of("澳大利亚", "澳洲", "悉尼", "墨尔本", "australia", "sydney", "melbourne")),
            new RegionEntry("新西兰", "日韩澳新", List.of("新西兰", "奥克兰", "new zealand", "auckland")),
            new RegionEntry("巴布亚新几内亚", "日韩澳新", List.of("巴布亚新几内亚", "papua new guinea")),
            new RegionEntry("斐济", "日韩澳新", List.of("斐济", "fiji"))
    );

    private static final List<String> CONTINENT_KEYWORDS = List.of(
            "东南亚", "非洲", "东非", "西非", "中非", "北非", "南非", "中东", "西亚", "南亚", "欧洲", "西欧", "东欧", "中亚",
            "美洲", "北美", "南美", "拉美", "日韩", "澳新", "大洋洲", "海外", "驻外", "出国", "国外", "境外",
            "overseas", "southeast asia", "africa", "middle east", "europe", "latin america"
    );

    private static final List<String> DOMESTIC_PLACE_SUFFIXES = List.of(
            "城", "园", "花园", "广场", "大厦", "小区", "苑", "路", "街", "大道", "中心", "小镇");

    private static final String SEGMENT_DELIMITERS = "/／·•-－–—,，、";
    private static final Map<String, RegionEntry> REGIONS_BY_ALIAS = ENTRIES.stream()
            .flatMap(entry -> entry.aliases().stream().map(alias -> Map.entry(alias, entry)))
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    // 长别名优先且匹配区间不重叠，避免同一段“索马里”或“南苏丹”也命中较短的国家名。
    private static final Pattern REGION_ALIAS = Pattern.compile(REGIONS_BY_ALIAS.keySet().stream()
            .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
            .map(alias -> alias.charAt(0) < 128
                    ? "(?<![\\p{L}\\p{N}])" + Pattern.quote(alias) + "(?![\\p{L}\\p{N}])"
                    : Pattern.quote(alias))
            .collect(Collectors.joining("|")));

    public static RegionEntry matchRegion(String... texts) {
        if (texts == null) return null;
        for (String text : texts) {
            if (text == null || text.isBlank()) continue;
            String lower = text.trim().toLowerCase(Locale.ROOT);
            RegionEntry entry = matchRegionInField(lower);
            if (entry != null) return entry;
        }
        return null;
    }

    private static RegionEntry matchRegionInField(String text) {
        var matches = REGION_ALIAS.matcher(text);
        String longestAlias = "";
        while (matches.find()) {
            String alias = matches.group();
            boolean fullSegment = (matches.start() == 0 || isSegmentDelimiter(text.charAt(matches.start() - 1)))
                    && (matches.end() == text.length() || isSegmentDelimiter(text.charAt(matches.end())));
            if (fullSegment) return REGIONS_BY_ALIAS.get(alias);
            if (alias.length() > longestAlias.length() && !hasDomesticPlaceSuffix(text, matches.end())) {
                longestAlias = alias;
            }
        }
        return REGIONS_BY_ALIAS.get(longestAlias);
    }

    private static boolean isSegmentDelimiter(char value) {
        return Character.isWhitespace(value) || SEGMENT_DELIMITERS.indexOf(value) >= 0;
    }

    private static boolean hasDomesticPlaceSuffix(String text, int end) {
        return DOMESTIC_PLACE_SUFFIXES.stream().anyMatch(suffix -> text.startsWith(suffix, end));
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
            boolean placeName = hasDomesticPlaceSuffix(text, end);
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
            case "非洲", "东非", "西非", "中非", "北非", "南非", "africa" -> "非洲";
            case "中东", "西亚", "middle east" -> "中东";
            case "南亚" -> "南亚";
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
        if (homeCity != null) userIntent.append(homeCity);
        if (preferredDistricts != null) {
            for (String d : preferredDistricts) {
                if (d != null) userIntent.append('\n').append(d);
            }
        }
        if (targetRoles != null) {
            for (String r : targetRoles) {
                if (r != null) userIntent.append('\n').append(r);
            }
        }
        String intentLower = userIntent.toString().toLowerCase(Locale.ROOT);
        if (intentLower.isBlank()) return false;

        RegionEntry jobEntry = matchRegion(extractRegionLabel(jobLocation, jobAddress));
        if (jobEntry != null) {
            var matches = REGION_ALIAS.matcher(intentLower);
            while (matches.find()) {
                if (jobEntry.equals(REGIONS_BY_ALIAS.get(matches.group())) && !hasDomesticPlaceSuffix(intentLower, matches.end())) {
                    return true;
                }
            }
        }
        String continent = extractContinent(jobLocation, jobAddress);
        if (continent != null && containsContinentKeyword(intentLower, continent)) {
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

}
