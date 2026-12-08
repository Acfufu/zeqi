package com.zeqi.application.scoring.service;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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

    public record RegionEntry(String label, String continent, String majorContinent, String subRegion,
                              List<String> countryAliases, List<List<String>> cityAliases) {
        public RegionEntry(String label, String continent, String majorContinent, String subRegion, List<String> aliases) {
            this(label, continent, majorContinent, subRegion, aliases, List.of());
        }

        public RegionEntry(String label, String continent, List<String> aliases) {
            this(label, continent, inferMajorContinent(continent), inferDefaultSubRegion(continent), aliases);
        }
    }

    private static String inferMajorContinent(String continent) {
        if (continent == null) return "海外";
        return switch (continent) {
            case "东南亚", "中东", "南亚", "中亚", "东亚", "西亚", "北亚", "亚洲" -> "亚洲";
            case "非洲" -> "非洲";
            case "欧洲" -> "欧洲";
            case "美洲" -> "美洲";
            case "大洋洲" -> "大洋洲";
            default -> "海外";
        };
    }

    private static String inferDefaultSubRegion(String continent) {
        if (continent == null) return "";
        return switch (continent) {
            case "中东" -> "西亚";
            case "东南亚", "南亚", "中亚", "东亚", "西亚", "北亚" -> continent;
            default -> "";
        };
    }

    private static final List<RegionEntry> ENTRIES = List.of(
            // 亚洲 · 东南亚
            new RegionEntry("新加坡", "东南亚", "亚洲", "东南亚", List.of("新加坡", "singapore")),
            new RegionEntry("越南", "东南亚", "亚洲", "东南亚", List.of("越南", "vietnam"), List.of(List.of("河内", "hanoi"), List.of("胡志明", "ho chi minh", "ho chi minh city"), List.of("海防"))),
            new RegionEntry("泰国", "东南亚", "亚洲", "东南亚", List.of("泰国", "thailand"), List.of(List.of("曼谷", "bangkok"), List.of("清迈"), List.of("罗勇"))),
            new RegionEntry("印尼", "东南亚", "亚洲", "东南亚", List.of("印尼", "印度尼西亚", "indonesia"), List.of(List.of("雅加达", "jakarta"), List.of("苏拉威西"), List.of("巴厘岛"))),
            new RegionEntry("马来西亚", "东南亚", "亚洲", "东南亚", List.of("马来西亚", "大马", "malaysia"), List.of(List.of("吉隆坡", "kuala lumpur"), List.of("槟城"), List.of("新山"))),
            new RegionEntry("柬埔寨", "东南亚", "亚洲", "东南亚", List.of("柬埔寨", "cambodia"), List.of(List.of("金边", "phnom penh"), List.of("西港", "西哈努克"))),
            new RegionEntry("菲律宾", "东南亚", "亚洲", "东南亚", List.of("菲律宾", "philippines"), List.of(List.of("马尼拉", "manila"), List.of("宿务"))),
            new RegionEntry("老挝", "东南亚", "亚洲", "东南亚", List.of("老挝", "laos"), List.of(List.of("万象", "vientiane"))),
            new RegionEntry("缅甸", "东南亚", "亚洲", "东南亚", List.of("缅甸", "myanmar"), List.of(List.of("仰光"))),
            new RegionEntry("文莱", "东南亚", "亚洲", "东南亚", List.of("文莱", "brunei")),
            new RegionEntry("东帝汶", "东南亚", "亚洲", "东南亚", List.of("东帝汶", "timor-leste")),
            // 非洲 · 西非 / 东非 / 中非 / 北非 / 南部非洲
            new RegionEntry("尼日利亚", "非洲", "非洲", "西非", List.of("尼日利亚", "nigeria"), List.of(List.of("拉各斯", "lagos"), List.of("阿布贾"))),
            new RegionEntry("肯尼亚", "非洲", "非洲", "东非", List.of("肯尼亚", "kenya"), List.of(List.of("内罗毕", "nairobi"))),
            new RegionEntry("坦桑尼亚", "非洲", "非洲", "东非", List.of("坦桑尼亚", "tanzania"), List.of(List.of("达累斯萨拉姆"))),
            new RegionEntry("乌干达", "非洲", "非洲", "东非", List.of("乌干达", "uganda"), List.of(List.of("坎帕拉", "kampala"))),
            new RegionEntry("埃塞俄比亚", "非洲", "非洲", "东非", List.of("埃塞俄比亚", "ethiopia"), List.of(List.of("亚的斯亚贝巴"))),
            new RegionEntry("南非", "非洲", "非洲", "南部非洲", List.of("南非", "south africa"), List.of(List.of("约翰内斯堡"), List.of("开普敦"))),
            new RegionEntry("赞比亚", "非洲", "非洲", "东非", List.of("赞比亚", "zambia"), List.of(List.of("卢萨卡"))),
            new RegionEntry("加纳", "非洲", "非洲", "西非", List.of("加纳", "ghana"), List.of(List.of("阿克拉", "accra"))),
            new RegionEntry("安哥拉", "非洲", "非洲", "中非", List.of("安哥拉", "angola"), List.of(List.of("罗安达", "luanda"))),
            new RegionEntry("刚果(金)", "非洲", "非洲", "中非",
                    List.of("刚果(金)", "刚果（金）", "刚果金", "刚果民主共和国", "民主刚果", "drc", "dr congo",
                            "democratic republic of the congo", "democratic republic of congo", "congo-kinshasa", "congo (kinshasa)"),
                    List.of(List.of("金沙萨", "kinshasa"))),
            new RegionEntry("刚果(布)", "非洲", "非洲", "中非",
                    List.of("刚果(布)", "刚果（布）", "刚果布", "刚果共和国", "republic of the congo", "republic of congo",
                            "congo-brazzaville", "congo (brazzaville)"),
                    List.of(List.of("布拉柴维尔", "brazzaville"))),
            new RegionEntry("刚果", "非洲", "非洲", "中非", List.of("刚果", "congo")),
            new RegionEntry("埃及", "非洲", "非洲", "北非", List.of("埃及", "egypt"), List.of(List.of("开罗", "cairo"))),
            new RegionEntry("摩洛哥", "非洲", "非洲", "北非", List.of("摩洛哥", "morocco"), List.of(List.of("卡萨布兰卡"))),
            new RegionEntry("阿尔及利亚", "非洲", "非洲", "北非", List.of("阿尔及利亚", "algeria")),
            new RegionEntry("几内亚", "非洲", "非洲", "西非", List.of("几内亚", "guinea"), List.of(List.of("科纳克里"))),
            new RegionEntry("几内亚比绍", "非洲", "非洲", "西非", List.of("几内亚比绍", "guinea-bissau", "guinea bissau")),
            new RegionEntry("津巴布韦", "非洲", "非洲", "东非", List.of("津巴布韦", "zimbabwe"), List.of(List.of("哈拉雷"))),
            new RegionEntry("科特迪瓦", "非洲", "非洲", "西非", List.of("科特迪瓦", "cote d'ivoire", "ivory coast"), List.of(List.of("阿比让"))),
            new RegionEntry("卢旺达", "非洲", "非洲", "东非", List.of("卢旺达", "rwanda"), List.of(List.of("基加利", "kigali"))),
            new RegionEntry("喀麦隆", "非洲", "非洲", "中非", List.of("喀麦隆", "cameroon"), List.of(List.of("杜阿拉", "douala"), List.of("雅温得"))),
            new RegionEntry("塞内加尔", "非洲", "非洲", "西非", List.of("塞内加尔", "senegal"), List.of(List.of("达喀尔"))),
            new RegionEntry("莫桑比克", "非洲", "非洲", "东非", List.of("莫桑比克", "mozambique"), List.of(List.of("马普托"))),
            new RegionEntry("纳米比亚", "非洲", "非洲", "南部非洲", List.of("纳米比亚", "namibia"), List.of(List.of("温得和克"))),
            new RegionEntry("博茨瓦纳", "非洲", "非洲", "南部非洲", List.of("博茨瓦纳", "botswana"), List.of(List.of("哈博罗内"))),
            new RegionEntry("马达加斯加", "非洲", "非洲", "东非", List.of("马达加斯加", "madagascar")),
            new RegionEntry("乍得", "非洲", "非洲", "中非", List.of("乍得", "恩贾梅纳", "chad")),
            new RegionEntry("贝宁", "非洲", "非洲", "西非", List.of("贝宁", "benin"), List.of(List.of("科托努"))),
            new RegionEntry("苏丹", "非洲", "非洲", "北非", List.of("苏丹", "sudan"), List.of(List.of("喀土穆"))),
            new RegionEntry("南苏丹", "非洲", "非洲", "东非", List.of("南苏丹", "south sudan"), List.of(List.of("朱巴", "juba"))),
            new RegionEntry("利比亚", "非洲", "非洲", "北非", List.of("利比亚", "libya"), List.of(List.of("的黎波里"))),
            new RegionEntry("多哥", "非洲", "非洲", "西非", List.of("多哥", "togo"), List.of(List.of("洛美"))),
            new RegionEntry("马里", "非洲", "非洲", "西非", List.of("马里", "mali"), List.of(List.of("巴马科"))),
            new RegionEntry("索马里", "非洲", "非洲", "东非", List.of("索马里", "somalia"), List.of(List.of("摩加迪沙"))),
            new RegionEntry("布基纳法索", "非洲", "非洲", "西非", List.of("布基纳法索", "burkina faso")),
            new RegionEntry("马拉维", "非洲", "非洲", "东非", List.of("马拉维", "malawi")),
            new RegionEntry("塞拉利昂", "非洲", "非洲", "西非", List.of("塞拉利昂", "sierra leone")),
            new RegionEntry("吉布提", "非洲", "非洲", "东非", List.of("吉布提", "djibouti")),
            new RegionEntry("尼日尔", "非洲", "非洲", "西非", List.of("尼日尔", "niger")),
            new RegionEntry("毛里塔尼亚", "非洲", "非洲", "西非", List.of("毛里塔尼亚", "mauritania")),
            new RegionEntry("加蓬", "非洲", "非洲", "中非", List.of("加蓬", "gabon")),
            new RegionEntry("赤道几内亚", "非洲", "非洲", "中非", List.of("赤道几内亚", "equatorial guinea")),
            new RegionEntry("突尼斯", "非洲", "非洲", "北非", List.of("突尼斯", "tunisia")),
            new RegionEntry("利比里亚", "非洲", "非洲", "西非", List.of("利比里亚", "liberia")),
            new RegionEntry("布隆迪", "非洲", "非洲", "东非", List.of("布隆迪", "burundi")),
            new RegionEntry("毛里求斯", "非洲", "非洲", "东非", List.of("毛里求斯", "mauritius")),
            new RegionEntry("冈比亚", "非洲", "非洲", "西非", List.of("冈比亚", "gambia")),
            new RegionEntry("中非共和国", "非洲", "非洲", "中非", List.of("中非共和国", "central african republic")),
            // 亚洲 · 西亚(中东) 与 南亚
            new RegionEntry("阿联酋", "中东", "亚洲", "西亚", List.of("阿联酋", "uae"), List.of(List.of("迪拜", "dubai"), List.of("阿布扎比", "abu dhabi"))),
            new RegionEntry("沙特", "中东", "亚洲", "西亚", List.of("沙特", "沙特阿拉伯", "saudi"), List.of(List.of("利雅得", "riyadh"), List.of("吉达"))),
            new RegionEntry("卡塔尔", "中东", "亚洲", "西亚", List.of("卡塔尔", "qatar"), List.of(List.of("多哈", "doha"))),
            new RegionEntry("阿曼", "中东", "亚洲", "西亚", List.of("阿曼", "oman"), List.of(List.of("马斯喀特"))),
            new RegionEntry("科威特", "中东", "亚洲", "西亚", List.of("科威特", "kuwait")),
            new RegionEntry("伊拉克", "中东", "亚洲", "西亚", List.of("伊拉克", "iraq"), List.of(List.of("巴格达"), List.of("巴士拉"))),
            new RegionEntry("土耳其", "中东", "亚洲", "西亚", List.of("土耳其", "turkey"), List.of(List.of("伊斯坦布尔", "istanbul"))),
            new RegionEntry("伊朗", "中东", "亚洲", "西亚", List.of("伊朗", "iran"), List.of(List.of("德黑兰"))),
            new RegionEntry("以色列", "中东", "亚洲", "西亚", List.of("以色列", "israel"), List.of(List.of("特拉维夫"))),
            new RegionEntry("约旦", "中东", "亚洲", "西亚", List.of("约旦", "jordan"), List.of(List.of("安曼", "amman"))),
            new RegionEntry("巴林", "中东", "亚洲", "西亚", List.of("巴林", "bahrain")),
            new RegionEntry("黎巴嫩", "中东", "亚洲", "西亚", List.of("黎巴嫩", "lebanon")),
            new RegionEntry("也门", "中东", "亚洲", "西亚", List.of("也门", "yemen")),
            new RegionEntry("叙利亚", "中东", "亚洲", "西亚", List.of("叙利亚", "syria")),
            new RegionEntry("塞浦路斯", "中东", "亚洲", "西亚", List.of("塞浦路斯", "cyprus")),
            new RegionEntry("亚美尼亚", "中东", "亚洲", "西亚", List.of("亚美尼亚", "armenia")),
            new RegionEntry("巴基斯坦", "南亚", "亚洲", "南亚", List.of("巴基斯坦", "pakistan"), List.of(List.of("伊斯兰堡"), List.of("卡拉奇"), List.of("拉合尔"))),
            new RegionEntry("孟加拉", "南亚", "亚洲", "南亚", List.of("孟加拉", "孟加拉国", "bangladesh"), List.of(List.of("达卡"))),
            new RegionEntry("斯里兰卡", "南亚", "亚洲", "南亚", List.of("斯里兰卡", "sri lanka"), List.of(List.of("科伦坡"))),
            new RegionEntry("印度", "南亚", "亚洲", "南亚", List.of("印度", "india"), List.of(List.of("新德里"), List.of("孟买"), List.of("班加罗尔"))),
            new RegionEntry("尼泊尔", "南亚", "亚洲", "南亚", List.of("尼泊尔", "nepal"), List.of(List.of("加德满都"))),
            new RegionEntry("马尔代夫", "南亚", "亚洲", "南亚", List.of("马尔代夫", "maldives")),
            // 欧洲 · 西欧 / 东欧 / 南欧 / 北欧 / 中欧
            new RegionEntry("德国", "欧洲", "欧洲", "西欧", List.of("德国", "germany"), List.of(List.of("柏林", "berlin"), List.of("慕尼黑", "munich"), List.of("法兰克福"))),
            new RegionEntry("英国", "欧洲", "欧洲", "西欧", List.of("英国", "united kingdom"), List.of(List.of("伦敦", "london"), List.of("曼彻斯特"))),
            new RegionEntry("法国", "欧洲", "欧洲", "西欧", List.of("法国", "france"), List.of(List.of("巴黎", "paris"))),
            new RegionEntry("波兰", "欧洲", "欧洲", "东欧", List.of("波兰", "poland"), List.of(List.of("华沙", "warsaw"))),
            new RegionEntry("塞尔维亚", "欧洲", "欧洲", "东欧", List.of("塞尔维亚", "serbia"), List.of(List.of("贝尔格莱德"))),
            new RegionEntry("北马其顿", "欧洲", "欧洲", "东欧", List.of("北马其顿", "马其顿", "north macedonia", "macedonia")),
            new RegionEntry("匈牙利", "欧洲", "欧洲", "东欧", List.of("匈牙利", "hungary"), List.of(List.of("布达佩斯", "budapest"))),
            new RegionEntry("西班牙", "欧洲", "欧洲", "南欧", List.of("西班牙", "spain"), List.of(List.of("马德里", "madrid"), List.of("巴塞罗那"))),
            new RegionEntry("意大利", "欧洲", "欧洲", "南欧", List.of("意大利", "italy"), List.of(List.of("米兰", "milan"), List.of("罗马"))),
            new RegionEntry("荷兰", "欧洲", "欧洲", "西欧", List.of("荷兰", "netherlands"), List.of(List.of("阿姆斯特丹", "amsterdam"))),
            new RegionEntry("瑞士", "欧洲", "欧洲", "西欧", List.of("瑞士", "switzerland"), List.of(List.of("苏黎世", "zurich"))),
            new RegionEntry("俄罗斯", "欧洲", "欧洲", "东欧", List.of("俄罗斯", "russia"), List.of(List.of("莫斯科", "moscow"), List.of("圣彼得堡"))),
            new RegionEntry("希腊", "欧洲", "欧洲", "南欧", List.of("希腊", "greece"), List.of(List.of("雅典", "athens"))),
            new RegionEntry("捷克", "欧洲", "欧洲", "东欧", List.of("捷克", "czech"), List.of(List.of("布拉格", "prague"))),
            new RegionEntry("罗马尼亚", "欧洲", "欧洲", "东欧", List.of("罗马尼亚", "romania")),
            new RegionEntry("葡萄牙", "欧洲", "欧洲", "南欧", List.of("葡萄牙", "portugal"), List.of(List.of("里斯本", "lisbon"))),
            new RegionEntry("比利时", "欧洲", "欧洲", "西欧", List.of("比利时", "belgium"), List.of(List.of("布鲁塞尔"))),
            new RegionEntry("瑞典", "欧洲", "欧洲", "北欧", List.of("瑞典", "sweden"), List.of(List.of("斯德哥尔摩"))),
            new RegionEntry("挪威", "欧洲", "欧洲", "北欧", List.of("挪威", "norway"), List.of(List.of("奥斯陆"))),
            new RegionEntry("芬兰", "欧洲", "欧洲", "北欧", List.of("芬兰", "finland"), List.of(List.of("赫尔辛基"))),
            new RegionEntry("丹麦", "欧洲", "欧洲", "北欧", List.of("丹麦", "denmark"), List.of(List.of("哥本哈根"))),
            new RegionEntry("冰岛", "欧洲", "欧洲", "北欧", List.of("冰岛", "iceland")),
            new RegionEntry("奥地利", "欧洲", "欧洲", "西欧", List.of("奥地利", "austria"), List.of(List.of("维也纳", "vienna"))),
            new RegionEntry("爱尔兰", "欧洲", "欧洲", "西欧", List.of("爱尔兰", "ireland"), List.of(List.of("都柏林", "dublin"))),
            new RegionEntry("卢森堡", "欧洲", "欧洲", "西欧", List.of("卢森堡", "luxembourg")),
            new RegionEntry("保加利亚", "欧洲", "欧洲", "东欧", List.of("保加利亚", "bulgaria")),
            new RegionEntry("斯洛伐克", "欧洲", "欧洲", "东欧", List.of("斯洛伐克", "slovakia")),
            new RegionEntry("克罗地亚", "欧洲", "欧洲", "东欧", List.of("克罗地亚", "croatia")),
            new RegionEntry("白俄罗斯", "欧洲", "欧洲", "东欧", List.of("白俄罗斯", "belarus")),
            new RegionEntry("乌克兰", "欧洲", "欧洲", "东欧", List.of("乌克兰", "ukraine")),
            new RegionEntry("马耳他", "欧洲", "欧洲", "南欧", List.of("马耳他", "malta")),
            // 亚洲 · 中亚
            new RegionEntry("哈萨克斯坦", "中亚", "亚洲", "中亚", List.of("哈萨克斯坦", "kazakhstan"), List.of(List.of("阿拉木图"), List.of("阿斯塔纳"))),
            new RegionEntry("乌兹别克斯坦", "中亚", "亚洲", "中亚", List.of("乌兹别克斯坦", "uzbekistan"), List.of(List.of("塔什干"))),
            new RegionEntry("吉尔吉斯斯坦", "中亚", "亚洲", "中亚", List.of("吉尔吉斯斯坦", "kyrgyzstan"), List.of(List.of("比什凯克"))),
            new RegionEntry("塔吉克斯坦", "中亚", "亚洲", "中亚", List.of("塔吉克斯坦", "tajikistan")),
            new RegionEntry("土库曼斯坦", "中亚", "亚洲", "中亚", List.of("土库曼斯坦", "turkmenistan")),
            new RegionEntry("阿塞拜疆", "中亚", "亚洲", "西亚", List.of("阿塞拜疆", "azerbaijan")),
            new RegionEntry("格鲁吉亚", "中亚", "亚洲", "西亚", List.of("格鲁吉亚", "georgia")),
            new RegionEntry("蒙古", "中亚", "亚洲", "东亚", List.of("蒙古", "蒙古国", "mongolia"), List.of(List.of("乌兰巴托"))),
            // 美洲 · 北美洲 / 中美洲 / 南美洲
            new RegionEntry("美国", "美洲", "美洲", "北美洲", List.of("美国", "united states"), List.of(List.of("硅谷"), List.of("旧金山", "san francisco"), List.of("纽约", "new york"), List.of("西雅图", "seattle"), List.of("洛杉矶"))),
            new RegionEntry("加拿大", "美洲", "美洲", "北美洲", List.of("加拿大", "canada"), List.of(List.of("多伦多", "toronto"), List.of("温哥华", "vancouver"))),
            new RegionEntry("墨西哥", "美洲", "美洲", "北美洲", List.of("墨西哥", "mexico"), List.of(List.of("蒙特雷"), List.of("墨西哥城", "mexico city"))),
            new RegionEntry("巴西", "美洲", "美洲", "南美洲", List.of("巴西", "brazil"), List.of(List.of("圣保罗", "sao paulo"))),
            new RegionEntry("智利", "美洲", "美洲", "南美洲", List.of("智利", "chile"), List.of(List.of("圣地亚哥"))),
            new RegionEntry("秘鲁", "美洲", "美洲", "南美洲", List.of("秘鲁", "peru"), List.of(List.of("利马", "lima"))),
            new RegionEntry("哥伦比亚", "美洲", "美洲", "南美洲", List.of("哥伦比亚", "colombia"), List.of(List.of("波哥大"))),
            new RegionEntry("阿根廷", "美洲", "美洲", "南美洲", List.of("阿根廷", "argentina"), List.of(List.of("布宜诺斯艾利斯"))),
            new RegionEntry("厄瓜多尔", "美洲", "美洲", "南美洲", List.of("厄瓜多尔", "ecuador"), List.of(List.of("基多"))),
            new RegionEntry("委内瑞拉", "美洲", "美洲", "南美洲", List.of("委内瑞拉", "venezuela")),
            new RegionEntry("玻利维亚", "美洲", "美洲", "南美洲", List.of("玻利维亚", "bolivia")),
            new RegionEntry("乌拉圭", "美洲", "美洲", "南美洲", List.of("乌拉圭", "uruguay")),
            new RegionEntry("巴拉圭", "美洲", "美洲", "南美洲", List.of("巴拉圭", "paraguay")),
            new RegionEntry("巴拿马", "美洲", "美洲", "中美洲", List.of("巴拿马", "panama")),
            new RegionEntry("哥斯达黎加", "美洲", "美洲", "中美洲", List.of("哥斯达黎加", "costa rica")),
            new RegionEntry("古巴", "美洲", "美洲", "中美洲", List.of("古巴", "cuba")),
            new RegionEntry("多米尼加", "美洲", "美洲", "中美洲", List.of("多米尼加", "dominican republic")),
            new RegionEntry("牙买加", "美洲", "美洲", "中美洲", List.of("牙买加", "jamaica")),
            new RegionEntry("圭亚那", "美洲", "美洲", "南美洲", List.of("圭亚那", "guyana")),
            // 亚洲东亚（日韩朝）与大洋洲
            new RegionEntry("日本", "日韩澳新", "亚洲", "东亚", List.of("日本", "japan"), List.of(List.of("东京", "tokyo"), List.of("大阪", "osaka"))),
            new RegionEntry("韩国", "日韩澳新", "亚洲", "东亚", List.of("韩国", "korea"), List.of(List.of("首尔", "seoul"))),
            new RegionEntry("朝鲜", "日韩澳新", "亚洲", "东亚", List.of("朝鲜", "north korea"), List.of(List.of("平壤"))),
            new RegionEntry("澳大利亚", "日韩澳新", "大洋洲", "澳新", List.of("澳大利亚", "澳洲", "australia"), List.of(List.of("悉尼", "sydney"), List.of("墨尔本", "melbourne"))),
            new RegionEntry("新西兰", "日韩澳新", "大洋洲", "澳新", List.of("新西兰", "new zealand"), List.of(List.of("奥克兰", "auckland"))),
            new RegionEntry("巴布亚新几内亚", "日韩澳新", "大洋洲", "太平洋岛国", List.of("巴布亚新几内亚", "papua new guinea")),
            new RegionEntry("斐济", "日韩澳新", "大洋洲", "太平洋岛国", List.of("斐济", "fiji")),
            new RegionEntry("所罗门群岛", "日韩澳新", "大洋洲", "太平洋岛国", List.of("所罗门群岛", "solomon islands")),
            new RegionEntry("萨摩亚", "日韩澳新", "大洋洲", "太平洋岛国", List.of("萨摩亚", "samoa")),
            new RegionEntry("瓦努阿图", "日韩澳新", "大洋洲", "太平洋岛国", List.of("瓦努阿图", "vanuatu"))
    );

    private static final List<String> CONTINENT_KEYWORDS = List.of(
            "东南亚", "非洲", "东非", "西非", "中非", "北非", "南非", "中东", "西亚", "南亚", "欧洲", "西欧", "东欧", "中亚",
            "美洲", "北美", "南美", "拉美", "日韩", "澳新", "大洋洲", "海外", "驻外", "出国", "国外", "境外",
            "overseas", "southeast asia", "africa", "middle east", "europe", "latin america"
    );

    private static final List<String> DOMESTIC_PLACE_SUFFIXES = List.of(
            "城", "园", "花园", "广场", "大厦", "小区", "苑", "路", "街", "大道", "中心", "小镇");

    private static final String SEGMENT_DELIMITERS = "/／·•-－–—,，、";
    private static final String SCOPE_DELIMITERS = "\\s/／·•,，、;；|\\-－–—";
    private static final Set<String> UNRESTRICTED_TARGETS = Set.of("不限", "不限地区", "海外全部地区", "全部");
    private static final Set<String> SPECIFIC_CONGO_LABELS = Set.of("刚果(金)", "刚果(布)");
    private static final RegionEntry MAINLAND_CHINA = new RegionEntry("中国大陆", "东亚", "亚洲", "东亚",
            List.of("中国大陆", "大陆", "中国", "mainland china", "china"));
    private static final List<RegionEntry> WPIN_CHINA_REGIONS = List.of(
            MAINLAND_CHINA,
            new RegionEntry("中国香港", "东亚", "亚洲", "东亚", List.of("中国香港", "香港", "hong kong")),
            new RegionEntry("中国澳门", "东亚", "亚洲", "东亚", List.of("中国澳门", "澳门", "macao", "macau")),
            new RegionEntry("中国台湾", "东亚", "亚洲", "东亚", List.of("中国台湾", "台湾", "臺灣", "taiwan"),
                    List.of(List.of("台北", "臺北", "taipei")))
    );

    private record WpinScope(String label, String parent, String... aliases) {}

    private static final List<WpinScope> WPIN_SCOPES = List.of(
            new WpinScope("亚洲", null, "asia"),
            new WpinScope("东亚", "亚洲", "east asia", "eastern asia"),
            new WpinScope("东南亚", "亚洲", "southeast asia", "south east asia", "south-east asia", "southeastern asia"),
            new WpinScope("南亚", "亚洲", "south asia", "southern asia"),
            new WpinScope("西亚", "亚洲", "中东", "西亚/中东", "西亚（中东）", "西亚(中东)", "west asia", "western asia", "middle east"),
            new WpinScope("中亚", "亚洲", "central asia"),
            new WpinScope("北亚", "亚洲", "north asia", "northern asia"),
            new WpinScope("日韩", "东亚"),
            new WpinScope("非洲", null, "africa"),
            new WpinScope("东非", "非洲", "east africa", "eastern africa"),
            new WpinScope("西非", "非洲", "west africa", "western africa"),
            new WpinScope("中非", "非洲", "central africa", "middle africa"),
            new WpinScope("北非", "非洲", "north africa", "northern africa"),
            new WpinScope("南部非洲", "非洲", "southern africa"),
            new WpinScope("欧洲", null, "europe"),
            new WpinScope("西欧", "欧洲", "west europe", "western europe"),
            new WpinScope("中欧", "西欧", "central europe"),
            new WpinScope("东欧", "欧洲", "east europe", "eastern europe"),
            new WpinScope("南欧", "欧洲", "south europe", "southern europe"),
            new WpinScope("北欧", "欧洲", "north europe", "northern europe", "nordics"),
            new WpinScope("美洲", null, "americas", "the americas"),
            new WpinScope("北美洲", "美洲", "北美", "north america", "northern america"),
            new WpinScope("中美洲", "美洲", "中美", "加勒比", "中美洲/加勒比", "中美洲 / 加勒比", "central america", "caribbean"),
            new WpinScope("南美洲", "美洲", "南美", "south america"),
            new WpinScope("拉美", "美洲", "拉丁美洲", "latin america"),
            new WpinScope("大洋洲", null, "oceania"),
            new WpinScope("澳新", "大洋洲", "大洋洲/澳新", "australia and new zealand"),
            new WpinScope("太平洋岛国", "大洋洲", "pacific islands"),
            new WpinScope("日韩澳新", null)
    );

    private static final Map<String, WpinScope> WPIN_SCOPES_BY_ALIAS = WPIN_SCOPES.stream()
            .flatMap(scope -> Stream.concat(Stream.of(scope.label()), Arrays.stream(scope.aliases()))
                    .map(alias -> Map.entry(alias, scope)))
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    private static final Map<String, RegionEntry> REGIONS_BY_ALIAS = indexRegionAliases(ENTRIES.stream(), true);
    private static final Map<String, RegionEntry> WPIN_COUNTRIES_BY_ALIAS = indexRegionAliases(wpinEntries(), false);
    private static final Map<String, RegionEntry> WPIN_REGIONS_BY_ALIAS = indexRegionAliases(wpinEntries(), true);
    private static final Map<String, List<String>> WPIN_CITIES_BY_ALIAS = wpinEntries()
            .flatMap(entry -> entry.cityAliases().stream())
            .flatMap(group -> group.stream().map(alias -> Map.entry(alias, group)))
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

    private static final Pattern REGION_ALIAS = compileRegionAliases(REGIONS_BY_ALIAS.keySet());
    private static final Pattern WPIN_REGION_ALIAS = compileRegionAliases(WPIN_REGIONS_BY_ALIAS.keySet());
    // 每个子区必须独立成段，保留 Middle East 等带空格的完整别名。
    private static final Pattern WPIN_SCOPE_ALIAS = Pattern.compile(
            "(?<![^" + SCOPE_DELIMITERS + "])(?:"
                    + longestAliasesFirst(WPIN_SCOPES_BY_ALIAS.keySet()).map(Pattern::quote).collect(Collectors.joining("|"))
                    + ")(?![^" + SCOPE_DELIMITERS + "])");

    private static Stream<RegionEntry> wpinEntries() {
        return Stream.concat(ENTRIES.stream(), WPIN_CHINA_REGIONS.stream());
    }

    private static Map<String, RegionEntry> indexRegionAliases(Stream<RegionEntry> entries, boolean includeCities) {
        return entries.flatMap(entry -> {
            Stream<String> countryAliases = entry.countryAliases().stream();
            Stream<String> aliases = includeCities
                    ? Stream.concat(countryAliases, entry.cityAliases().stream().flatMap(List::stream)) : countryAliases;
            return aliases.map(alias -> Map.entry(alias, entry));
        }).collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static Stream<String> longestAliasesFirst(Set<String> aliases) {
        return aliases.stream().sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
    }

    private static Pattern compileRegionAliases(Set<String> aliases) {
        return Pattern.compile(longestAliasesFirst(aliases)
                .map(alias -> alias.charAt(0) < 128
                        ? "(?<![\\p{L}\\p{N}])" + Pattern.quote(alias) + "(?![\\p{L}\\p{N}])"
                        : Pattern.quote(alias))
                .collect(Collectors.joining("|")));
    }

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
            if (isFullSegment(text, matches.start(), matches.end())) return REGIONS_BY_ALIAS.get(alias);
            if (alias.length() > longestAlias.length() && !hasDomesticPlaceSuffix(text, matches.end())) {
                longestAlias = alias;
            }
        }
        return REGIONS_BY_ALIAS.get(longestAlias);
    }

    private static boolean isSegmentDelimiter(char value) {
        return Character.isWhitespace(value) || SEGMENT_DELIMITERS.indexOf(value) >= 0;
    }

    private static boolean isFullSegment(String text, int start, int end) {
        return (start == 0 || isSegmentDelimiter(text.charAt(start - 1)))
                && (end == text.length() || isSegmentDelimiter(text.charAt(end)));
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
        if (lower.contains("中国大陆")) return null;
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
                RegionEntry desired = REGIONS_BY_ALIAS.get(matches.group());
                if ((matchesCountry(desired, jobEntry) || matchesCountry(jobEntry, desired))
                        && !hasDomesticPlaceSuffix(intentLower, matches.end())) {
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

    private record WpinLocation(Set<RegionEntry> countries, Set<String> scopes, List<String> fields) {}

    public static boolean matchesTargetRegion(String location, String countryRegion, String jobName, String targetRegion) {
        return matchesTargetRegions(location, countryRegion, jobName, Collections.singletonList(targetRegion));
    }

    /** 外聘网采集时，每个岗位只解析一次，再与所选地区对比。 */
    public static boolean matchesTargetRegions(String location, String countryRegion, String jobName, List<String> targetRegions) {
        if (targetRegions == null || targetRegions.isEmpty()) return true;
        List<String> targets = targetRegions.stream().map(OverseasLocationCatalog::normalizeFilterText)
                .filter(target -> !target.isEmpty()).toList();
        if (targets.isEmpty() || targets.stream().anyMatch(UNRESTRICTED_TARGETS::contains)) return true;

        WpinLocation workplace = resolveWpinLocation(location, countryRegion, jobName);
        return targets.stream().anyMatch(target -> matchesWpinTarget(workplace, target));
    }

    private static boolean matchesWpinTarget(WpinLocation workplace, String target) {
        RegionEntry country = WPIN_COUNTRIES_BY_ALIAS.get(target);
        if (country != null) {
            return workplace.countries().stream().anyMatch(actual -> matchesCountry(country, actual));
        }
        WpinScope scope = WPIN_SCOPES_BY_ALIAS.get(target);
        if (scope != null) {
            Set<String> scopes = workplace.scopes();
            if (scopes.contains(scope.label())) return true;
            return switch (scope.label()) {
                case "日韩澳新" -> scopes.contains("日韩") || scopes.contains("澳新")
                        || (scopes.contains("大洋洲") && !scopes.contains("太平洋岛国"));
                case "拉美" -> scopes.contains("中美洲") || scopes.contains("南美洲");
                default -> false;
            };
        }
        List<String> cityAliases = WPIN_CITIES_BY_ALIAS.get(target);
        if (cityAliases != null) {
            return workplace.fields().stream().anyMatch(field ->
                    cityAliases.stream().anyMatch(alias -> containsContinentKeyword(field, alias)));
        }
        return workplace.fields().stream().anyMatch(field -> field.contains(target));
    }

    private static boolean matchesCountry(RegionEntry target, RegionEntry actual) {
        return target.equals(actual)
                || ("刚果".equals(target.label()) && SPECIFIC_CONGO_LABELS.contains(actual.label()));
    }

    private static WpinLocation resolveWpinLocation(String location, String countryRegion, String jobName) {
        String locationText = normalizeFilterText(location);
        String countryText = normalizeFilterText(countryRegion);
        List<String> fields = List.of(locationText, countryText);
        Set<RegionEntry> countries = findWpinCountries(locationText);
        if (countries.isEmpty()) countries = findWpinCountries(countryText);
        Set<String> scopes = new HashSet<>();
        readWpinScopes(locationText, scopes);
        readWpinScopes(countryText, scopes);

        if (countries.isEmpty() && scopes.isEmpty()) {
            String title = normalizeFilterText(jobName);
            countries = findWpinCountries(title);
            readWpinScopes(title, scopes);
            fields = List.of(locationText, countryText, title);
        }
        for (RegionEntry entry : countries) {
            addWpinScope(scopes, entry.majorContinent());
            addWpinScope(scopes, entry.subRegion());
            if ("俄罗斯".equals(entry.label())) addWpinScope(scopes, "北亚");
            if ("东亚".equals(entry.subRegion()) && "日韩澳新".equals(entry.continent())) {
                addWpinScope(scopes, "日韩");
            }
        }
        return new WpinLocation(countries, scopes, fields);
    }

    private static Set<RegionEntry> findWpinCountries(String text) {
        if (text.isEmpty()) return Set.of();
        var matches = WPIN_REGION_ALIAS.matcher(text);
        Set<RegionEntry> exact = new LinkedHashSet<>();
        Set<RegionEntry> partial = new LinkedHashSet<>();
        while (matches.find()) {
            RegionEntry country = WPIN_REGIONS_BY_ALIAS.get(matches.group());
            if (isFullSegment(text, matches.start(), matches.end())) {
                exact.add(country);
            } else if (!hasDomesticPlaceSuffix(text, matches.end())) {
                partial.add(country);
            }
        }
        if (!exact.isEmpty()) return exact;
        if (GeoLocationService.isKnownDomesticCity(text)) return Set.of(MAINLAND_CHINA);
        return partial;
    }

    private static void readWpinScopes(String text, Set<String> scopes) {
        var matches = WPIN_SCOPE_ALIAS.matcher(text);
        while (matches.find()) addWpinScope(scopes, matches.group());
    }

    private static void addWpinScope(Set<String> scopes, String alias) {
        WpinScope scope = WPIN_SCOPES_BY_ALIAS.get(alias);
        while (scope != null && scopes.add(scope.label())) {
            scope = scope.parent() != null ? WPIN_SCOPES_BY_ALIAS.get(scope.parent()) : null;
        }
    }

    private static String normalizeFilterText(String text) {
        return text == null ? "" : text.strip().toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+", " ");
    }

    public static List<String> listContinentFilters() {
        return List.of("东南亚", "非洲", "中东", "欧洲", "美洲", "中亚", "日韩澳新");
    }

}
