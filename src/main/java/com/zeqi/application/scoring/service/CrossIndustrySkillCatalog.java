package com.zeqi.application.scoring.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨行业岗位技能与能力要求统一词库（Single Source of Truth）。
 * <p>
 * 分层架构：
 * 1. 内置基准层：从 classpath 只读资源 {@code skill-catalog-builtin.json} 加载，随版本可持续扩充；
 * 2. 用户覆盖/增量层：由 {@link SkillCatalogService} 读取 SQLite {@code user_skill_catalog_entry}
 *    与内置基准层合成不可变 {@link CatalogSnapshot} 并原子切换运行时快照；
 * 3. 无 Spring 容器的纯单元测试自动使用内置基准快照，保持零副作用与 100% 向后兼容。
 * <p>
 * 统一服务于：
 * - {@link MarketInsightService} 的 JD 高频技能需求、挂牌均薪溢价与个人缺口对比；
 * - {@link PreScreenScoringService} 的核心/加分技能同义别名规则评分；
 * - {@link ResumeParserService} 与 {@link PreferenceProfileService} 的 0-Key 本地简历技能提取；
 * - {@link UserResumeService} 在线简历体检与 {@link JobTrackService} AI 零编造技能回源核验。
 */
public final class CrossIndustrySkillCatalog {

    private CrossIndustrySkillCatalog() {}

    public static final String BUILTIN_RESOURCE_PATH = "/skill-catalog-builtin.json";

    public static final String CAT_TECH_AI = "TECH_AI";
    public static final String CAT_PRODUCT_OPS = "PRODUCT_OPS";
    public static final String CAT_DESIGN_MEDIA = "DESIGN_MEDIA";
    public static final String CAT_MARKETING_SALES = "MARKETING_SALES";
    public static final String CAT_FINANCE_LEGAL = "FINANCE_LEGAL";
    public static final String CAT_HR_ADMIN = "HR_ADMIN";
    public static final String CAT_ENGINEERING_SUPPLY = "ENGINEERING_SUPPLY";
    public static final String CAT_MEDICAL_HEALTH = "MEDICAL_HEALTH";
    public static final String CAT_EDUCATION_CONTENT = "EDUCATION_CONTENT";
    public static final String CAT_TRADE_SERVICE = "TRADE_SERVICE";
    public static final String CAT_GENERAL = "GENERAL";
    public static final String CAT_USER_CUSTOM = "USER_CUSTOM";

    public static final String SOURCE_BUILTIN = "BUILTIN";
    public static final String SOURCE_BUILTIN_OVERRIDE = "BUILTIN_OVERRIDE";
    public static final String SOURCE_USER_ADDED = "USER_ADDED";
    public static final String SOURCE_JD_DISCOVERED = "JD_DISCOVERED";

    public static final Map<String, String> CATEGORY_LABELS;
    public static final List<String> ORDERED_CATEGORIES;
    public static final List<SkillDefinition> ALL_SKILLS;
    private static final Map<String, SkillDefinition> BUILTIN_BY_KEY;
    private static final CatalogSnapshot BUILTIN_SNAPSHOT;

    private static volatile CatalogSnapshot runtimeSnapshot;

    static {
        BuiltinCatalogData loaded = loadBuiltinResource();
        CATEGORY_LABELS = loaded.categoryLabels();
        ORDERED_CATEGORIES = loaded.orderedCategories();
        ALL_SKILLS = loaded.skills();

        Map<String, SkillDefinition> byKey = new LinkedHashMap<>();
        for (SkillDefinition def : ALL_SKILLS) {
            if (def.skillKey() != null && !def.skillKey().isBlank()) {
                byKey.put(def.skillKey(), def);
            }
        }
        BUILTIN_BY_KEY = Collections.unmodifiableMap(byKey);
        BUILTIN_SNAPSHOT = CatalogSnapshot.of(ALL_SKILLS);
        runtimeSnapshot = BUILTIN_SNAPSHOT;
    }

    public record SkillDefinition(
            String skillKey,
            String canonical,
            String category,
            List<String> aliases,
            String source,
            boolean enabled
    ) {
        /** 向后兼容的三参构造（用于临时自定义技能等场景） */
        public SkillDefinition(String canonical, String category, List<String> aliases) {
            this(null, canonical, category, aliases, SOURCE_USER_ADDED, true);
        }

        public String categoryLabel() {
            return CATEGORY_LABELS.getOrDefault(category, "综合能力");
        }
    }

    /**
     * 线程安全、不可变的运行时词库快照（读路径零锁）。
     */
    public static final class CatalogSnapshot {
        private final List<SkillDefinition> activeSkills;
        private final Map<String, List<String>> aliasesByCanonicalLower;
        private final Set<String> coveredTermsLower;
        private final Set<String> disabledTermsLower;

        private CatalogSnapshot(
                List<SkillDefinition> activeSkills,
                Map<String, List<String>> aliasesByCanonicalLower,
                Set<String> coveredTermsLower,
                Set<String> disabledTermsLower
        ) {
            this.activeSkills = activeSkills;
            this.aliasesByCanonicalLower = aliasesByCanonicalLower;
            this.coveredTermsLower = coveredTermsLower;
            this.disabledTermsLower = disabledTermsLower;
        }

        public static CatalogSnapshot of(List<SkillDefinition> definitions) {
            List<SkillDefinition> active = new ArrayList<>();
            Map<String, List<String>> byName = new LinkedHashMap<>();
            Set<String> covered = new LinkedHashSet<>();
            Set<String> disabled = new LinkedHashSet<>();
            if (definitions != null) {
                for (SkillDefinition def : definitions) {
                    if (def == null) continue;
                    String canon = def.canonical() != null ? def.canonical().trim() : "";
                    if (canon.isEmpty()) continue;
                    String canonLower = canon.toLowerCase(Locale.ROOT);
                    List<String> normAliases = normalizeAliases(def.aliases(), canon);
                    if (!def.enabled()) {
                        disabled.add(canonLower);
                        disabled.addAll(normAliases);
                        SkillDefinition builtin = BUILTIN_BY_KEY.get(def.skillKey());
                        if (builtin != null) disabled.add(builtin.canonical().toLowerCase(Locale.ROOT));
                        continue;
                    }
                    SkillDefinition clean = new SkillDefinition(
                            def.skillKey(),
                            canon,
                            normalizeCategory(def.category()),
                            normAliases,
                            def.source() != null ? def.source() : SOURCE_BUILTIN,
                            true
                    );
                    active.add(clean);
                    byName.put(canonLower, normAliases);
                    covered.add(canonLower);
                    covered.addAll(normAliases);
                }
            }
            for (SkillDefinition def : active) {
                SkillDefinition builtin = BUILTIN_BY_KEY.get(def.skillKey());
                if (builtin == null || builtin.canonical().equalsIgnoreCase(def.canonical())) continue;
                List<String> terms = new ArrayList<>(def.aliases());
                terms.add(def.canonical().toLowerCase(Locale.ROOT));
                byName.putIfAbsent(builtin.canonical().toLowerCase(Locale.ROOT), List.copyOf(terms));
            }
            return new CatalogSnapshot(
                    List.copyOf(active),
                    Collections.unmodifiableMap(byName),
                    Collections.unmodifiableSet(covered),
                    Collections.unmodifiableSet(disabled)
            );
        }

        public List<SkillDefinition> activeSkills() {
            return activeSkills;
        }

        public Map<String, List<String>> aliasesByCanonicalLower() {
            return aliasesByCanonicalLower;
        }

        public Set<String> coveredTermsLower() {
            return coveredTermsLower;
        }

        public Set<String> disabledTermsLower() {
            return disabledTermsLower;
        }
    }

    private record BuiltinCatalogData(
            Map<String, String> categoryLabels,
            List<String> orderedCategories,
            List<SkillDefinition> skills
    ) {}

    private static BuiltinCatalogData loadBuiltinResource() {
        Map<String, String> labels = new LinkedHashMap<>();
        List<String> order = new ArrayList<>();
        List<SkillDefinition> skills = new ArrayList<>();

        try (InputStream in = CrossIndustrySkillCatalog.class.getResourceAsStream(BUILTIN_RESOURCE_PATH)) {
            if (in == null) {
                throw new IllegalStateException("找不到内置技能词库资源文件: " + BUILTIN_RESOURCE_PATH);
            }
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(in);

            JsonNode catsNode = root.path("categories");
            if (catsNode.isArray()) {
                for (JsonNode c : catsNode) {
                    String code = c.path("code").asText("").trim();
                    String label = c.path("label").asText("").trim();
                    if (!code.isEmpty() && !label.isEmpty()) {
                        labels.put(code, label);
                        order.add(code);
                    }
                }
            }
            if (!labels.containsKey(CAT_USER_CUSTOM)) {
                labels.put(CAT_USER_CUSTOM, "个人自填技能");
                order.add(CAT_USER_CUSTOM);
            }

            JsonNode skillsNode = root.path("skills");
            if (skillsNode.isArray()) {
                for (JsonNode s : skillsNode) {
                    String key = s.path("key").asText("").trim();
                    String canonical = s.path("canonical").asText("").trim();
                    String category = s.path("category").asText(CAT_GENERAL).trim();
                    if (canonical.isEmpty()) continue;
                    List<String> aliases = new ArrayList<>();
                    JsonNode aliasesNode = s.path("aliases");
                    if (aliasesNode.isArray()) {
                        for (JsonNode a : aliasesNode) {
                            String v = a.asText("").trim();
                            if (!v.isEmpty()) aliases.add(v);
                        }
                    }
                    skills.add(new SkillDefinition(
                            key.isEmpty() ? ("builtin:" + canonical.toLowerCase(Locale.ROOT)) : key,
                            canonical,
                            labels.containsKey(category) ? category : CAT_GENERAL,
                            normalizeAliases(aliases, canonical),
                            SOURCE_BUILTIN,
                            true
                    ));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("解析内置技能词库资源失败: " + BUILTIN_RESOURCE_PATH, e);
        }

        return new BuiltinCatalogData(
                Collections.unmodifiableMap(labels),
                List.copyOf(order),
                List.copyOf(skills)
        );
    }

    public static List<String> normalizeAliases(List<String> rawAliases, String fallbackCanonical) {
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (rawAliases != null) {
            for (String a : rawAliases) {
                if (a != null && !a.isBlank()) {
                    normalized.add(a.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (normalized.isEmpty() && fallbackCanonical != null && !fallbackCanonical.isBlank()) {
            normalized.add(fallbackCanonical.trim().toLowerCase(Locale.ROOT));
        }
        return List.copyOf(normalized);
    }

    public static String normalizeCategory(String categoryCode) {
        if (categoryCode == null || categoryCode.isBlank()) {
            return CAT_GENERAL;
        }
        String clean = categoryCode.trim().toUpperCase(Locale.ROOT);
        return CATEGORY_LABELS.containsKey(clean) ? clean : CAT_GENERAL;
    }

    public static boolean isManagedCategory(String categoryCode) {
        if (categoryCode == null || categoryCode.isBlank()) return false;
        String clean = categoryCode.trim().toUpperCase(Locale.ROOT);
        return CATEGORY_LABELS.containsKey(clean) && !CAT_USER_CUSTOM.equals(clean);
    }

    public static String categoryLabel(String categoryCode) {
        return CATEGORY_LABELS.getOrDefault(categoryCode, "综合能力");
    }

    public static List<String> orderedCategories() {
        return ORDERED_CATEGORIES;
    }

    public static List<String> managedCategories() {
        return ORDERED_CATEGORIES.stream().filter(c -> !CAT_USER_CUSTOM.equals(c)).toList();
    }

    public static Set<String> allCategoryCodes() {
        return CATEGORY_LABELS.keySet();
    }

    public static List<SkillDefinition> builtinSkills() {
        return ALL_SKILLS;
    }

    public static Map<String, SkillDefinition> builtinByKey() {
        return BUILTIN_BY_KEY;
    }

    /** 当前运行时生效词条列表（内置基准 + 用户覆盖/增量层合成，已过滤停用词条） */
    public static List<SkillDefinition> activeSkills() {
        return runtimeSnapshot.activeSkills();
    }

    public static CatalogSnapshot currentSnapshot() {
        return runtimeSnapshot;
    }

    /** 由 SkillCatalogService 在启动及增删改时原子刷新 */
    public static void installRuntimeSnapshot(CatalogSnapshot snapshot) {
        runtimeSnapshot = snapshot != null ? snapshot : BUILTIN_SNAPSHOT;
    }

    /** 重置回纯净内置基线（主要供单元测试清理使用） */
    public static void resetRuntimeSnapshot() {
        runtimeSnapshot = BUILTIN_SNAPSHOT;
    }

    /**
     * 判断文本（需已转小写）是否命中用户配置的某项技能或其生效词库中的任意同义别名。
     */
    public static boolean matchesProfileSkill(String textLower, String skill) {
        if (PreScreenScoringService.matchesTerm(textLower, skill)) return true;
        if (skill == null || skill.isBlank()) return false;
        List<String> aliases = runtimeSnapshot.aliasesByCanonicalLower()
                .getOrDefault(skill.trim().toLowerCase(Locale.ROOT), List.of());
        for (String alias : aliases) {
            if (PreScreenScoringService.matchesTerm(textLower, alias)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从简历或个人简介正文按词边界提取标准跨行业技能名（用于偏好画像与兼容抽取）。
     */
    public static List<String> extractSkillsFromText(String text, int limit) {
        if (text == null || text.isBlank() || limit <= 0) {
            return List.of();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (SkillDefinition def : runtimeSnapshot.activeSkills()) {
            boolean hit = PreScreenScoringService.matchesTerm(lower, def.canonical());
            if (!hit) {
                for (String alias : def.aliases()) {
                    if (PreScreenScoringService.matchesTerm(lower, alias)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (hit) {
                found.add(def.canonical());
                if (found.size() >= limit) {
                    break;
                }
            }
        }
        return new ArrayList<>(found);
    }

    /**
     * 从简历正文按当前生效词库提取细粒度技能标签（0-Key 本地解析专用）：
     * - 保留原文中自然大小写形式（如 "Figma"、"SQL"、"Tableau"、"数据分析"），避免把用户具体工具改写成聚合长标签；
     * - 同步响应用户自定义词条（优先保留自建标准名）与已停用词条（已停用词绝不再被提取）；
     * - 严格执行词边界匹配（避免 Google 误命中 Go、email 误命中 AI）。
     */
    public static List<String> extractResumeTermsFromText(String text, int limit) {
        if (text == null || text.isBlank() || limit <= 0) {
            return List.of();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        LinkedHashMap<String, String> foundByLower = new LinkedHashMap<>();

        for (SkillDefinition def : runtimeSnapshot.activeSkills()) {
            if (foundByLower.size() >= limit) break;
            boolean isUserCustom = SOURCE_USER_ADDED.equals(def.source())
                    || SOURCE_JD_DISCOVERED.equals(def.source());

            if (PreScreenScoringService.matchesTerm(lower, def.canonical())) {
                String key = def.canonical().toLowerCase(Locale.ROOT);
                foundByLower.putIfAbsent(key, def.canonical());
                if (foundByLower.size() >= limit) break;
                if (isUserCustom) continue;
            }

            boolean aliasMatched = false;
            for (String alias : def.aliases()) {
                if (foundByLower.size() >= limit) break;
                if (!PreScreenScoringService.matchesTerm(lower, alias)) continue;
                aliasMatched = true;
                if (isUserCustom) {
                    String canonKey = def.canonical().toLowerCase(Locale.ROOT);
                    foundByLower.putIfAbsent(canonKey, def.canonical());
                    break;
                }
                String display = extractOriginalSurface(text, alias);
                String key = display.toLowerCase(Locale.ROOT);
                foundByLower.putIfAbsent(key, display);
            }
            if (aliasMatched && foundByLower.size() >= limit) {
                break;
            }
        }
        return new ArrayList<>(foundByLower.values());
    }

    static String extractOriginalSurface(String originalText, String aliasLower) {
        if (originalText == null || aliasLower == null || aliasLower.isBlank()) {
            return aliasLower != null ? aliasLower : "";
        }
        boolean asciiStart = isAsciiAlphaNum(aliasLower.charAt(0));
        char last = aliasLower.charAt(aliasLower.length() - 1);
        boolean asciiEnd = isAsciiAlphaNum(last) || last == '+' || last == '#';
        String left = asciiStart ? "(?<![A-Za-z0-9])" : "";
        String right = asciiEnd ? "(?![A-Za-z0-9+#])" : "";
        Pattern pattern = Pattern.compile(left + Pattern.quote(aliasLower) + right, Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(originalText);
        if (matcher.find()) {
            return matcher.group();
        }
        return aliasLower;
    }

    private static boolean isAsciiAlphaNum(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
    }
}
