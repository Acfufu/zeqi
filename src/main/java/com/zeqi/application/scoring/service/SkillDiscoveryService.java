package com.zeqi.application.scoring.service;

import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.dto.SkillCatalogModels.*;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.service.AiService;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T-20：基于本地已采集岗位的候选技能新词发现引擎（0-Key 规则 + 可选 AI 提炼双轨）。
 * <p>
 * 设计准则：
 * 1. 0-Key 独立可用：无需外部大模型、不引入重量分词库，直接聚合四平台 {@code job_labels} 原生标签
 *    + JD 正文技能句式/专业工具缩写/职业证书正则，快速挖掘未收录的高频硬技能；
 * 2. 80/20 多平台无关：通过 {@link PlatformJobAdapterRegistry} 统一扫描 Boss / 智联 / 猎聘 / 51job；
 * 3. 可选 AI 提炼零编造：发往模型前经 {@link ResumeSanitizer} 脱敏，模型吐出的每个候选词必须在本地扫描样本中
 *    实际回源命中至少 1 条岗位并计算真实覆盖率，严禁凭空编造。
 */
@Slf4j
@Service
public class SkillDiscoveryService {

    @FunctionalInterface
    public interface LlmCaller {
        AiService.AiChatResult call(String systemPrompt, String userPrompt, boolean expectJson, int timeoutSeconds);
    }

    private static final int DEFAULT_LIMIT = 30;
    private static final int MAX_LIMIT = 60;
    private static final int AI_TIMEOUT_SECONDS = 75;
    private static final int AI_REPAIR_TIMEOUT_SECONDS = 35;
    private static final int AI_MAX_SAMPLE_JDS = 28;
    private static final int AI_MAX_SNIPPET_CHARS = 340;

    /** JD 中引出技能/工具/证书清单的典型中文动词前缀 */
    private static final Pattern SKILL_CLAUSE_PATTERN = Pattern.compile(
            "(?:熟悉|熟练掌握|熟练使用|熟练运用|熟练操作|熟练|精通|掌握|擅长|具备|持有|拥有|了解|优先考虑|会使用|常用)"
                    + "([^。；;！!？?\\r\\n]{2,68})"
    );
    private static final Pattern CONTACT_LINK_PATTERN = Pattern.compile(
            "(?i)(?:https?://|www\\.|mailto:)[^\\s，。；、！？<>\"'）\\]】]+");
    private static final Pattern REDACTED_VALUE_PATTERN = Pattern.compile("\\[已脱敏[^\\]]*\\]");

    /** 英文/混排专业工具、框架、标准、认证缩写（如 Revit, SPSS, ISO13485, PowerBI, HubSpot） */
    private static final Pattern ASCII_TERM_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_])([A-Za-z][A-Za-z0-9+#./-]{1,18})(?![A-Za-z0-9_])"
    );

    /** 行业职业资格证书/职称短语 */
    private static final Pattern CERT_PATTERN = Pattern.compile(
            "([\\p{IsHan}A-Za-z0-9]{2,10}(?:资格证|执业证|工程师证|会计师|建造师|造价师|监理师|咨询师|营养师|药师|医师|律师证|审计师|税务师|精算师|等级证))"
    );

    /** 明显的薪资、年限、学历、工时、福利、状态杂词正则 */
    private static final Pattern NOISE_PATTERN = Pattern.compile(
            "(?i)(?:^\\d+[-~至到]?\\d*(?:年|个月|天|k|w|万|元|薪|人|岁|%|小时|天/周)$"
                    + "|^(?:大专|本科|硕士|博士|学历|经验|应届|实习|全职|兼职|不限|统招|及以上|以上|以下|急招|高薪|面议|双休|单休|大小周|朝九晚|轮班|倒班|白班|夜班|加班|弹性|居家|远程|驻场|外包|劳务|派遣|直招|内推|猎头).*$"
                    + "|.*(?:五险|一金|六险|二金|社保|公积金|年假|体检|餐补|房补|话补|交通补|高温补|补贴|补助|奖金|年终奖|全勤奖|底薪|提成|包吃|包住|宿舍|班车|下午茶|零食|团建|旅游|生日|节日|股票|期权|股权|分红|带薪|不加班|准时下班|扁平管理|氛围好|领导好|晋升|发展空间|通讯|医疗保险|商业保险).*$)"
    );

    /** JD 句式里常见的泛动词/软性套话，过滤后可大幅提升新词纯净度 */
    private static final Set<String> STOP_TERMS = Set.copyOf(List.of(
            "相关工作", "相关经验", "工作经验", "行业经验", "项目经验", "实战经验", "管理经验", "运营经验",
            "沟通能力", "沟通协调", "表达能力", "学习能力", "抗压能力", "执行力", "责任心", "团队合作",
            "团队协作", "团队精神", "团队意识", "自驱力", "主动性", "积极主动", "认真负责", "细心耐心",
            "吃苦耐劳", "思维清晰", "逻辑思维", "数据分析能力", "解决问题的能力", "问题解决", "独立思考",
            "办公软件", "常用办公软件", "电脑操作", "基本操作", "基本功", "专业知识", "相关专业", "相关领域",
            "相关工具", "相关软件", "相关技术", "相关技能", "相关证书", "行业动态", "市场动态", "业务流程",
            "工作流程", "公司制度", "法律法规", "国家法规", "岗位职责", "任职要求", "优先录取", "优先考虑",
            "良好沟通", "较强沟通", "出色沟通", "基本礼仪", "职业素养", "职业道德", "保密意识", "服务意识",
            "客户服务", "客户沟通", "客户需求", "市场分析", "日常管理", "日常工作", "日常运营", "日常维护",
            "项目推进", "项目落地", "协助完成", "独立完成", "配合团队", "完成领导", "出差", "适应出差",
            "接受出差", "可出差", "能出差", "常驻", "外派", "有驾照", "自带电脑", "无责底薪", "周末双休",
            "法定节假日", "节日福利", "员工旅游", "补充医疗", "年底双薪", "弹性打卡", "不打卡", "氛围轻松",
            "大牛带队", "免费零食", "餐费补贴", "交通补贴", "住房补贴", "技能培训", "定期团建",
            "互联网", "电商", "金融", "科技", "制造业", "服务业", "教育行业", "医疗行业", "快消", "零售",
            "销售", "运营", "产品", "设计", "开发", "测试", "财务", "人事", "行政", "客服", "法务", "市场",
            "主管", "经理", "专员", "助理", "总监", "工程师", "设计师", "顾问", "老师", "讲师"
    ));

    /** 英文常见非技能停用词 */
    private static final Set<String> ASCII_STOP_TERMS = Set.copyOf(List.of(
            "the", "and", "for", "with", "from", "that", "this", "have", "has", "are", "was", "were", "will",
            "can", "you", "your", "our", "all", "not", "but", "job", "work", "team", "good", "well", "more",
            "http", "https", "www", "com", "cn", "net", "org", "html", "htm", "pdf", "doc", "docx", "txt",
            "jpg", "png", "gif", "zip", "rar", "app", "web", "pc", "h5", "url", "uri", "id", "no", "ok",
            "yes", "tel", "fax", "qq", "vx", "wx", "wechat", "email", "mail", "hr", "ceo", "cto", "cfo",
            "coo", "vp", "gm", "boss", "vip", "top", "new", "hot", "pro", "plus", "max", "mini", "etc",
            "eg", "ie", "vs", "to", "in", "on", "at", "by", "of", "or", "as", "be", "is", "it", "an", "am",
            "pm", "day", "week", "year", "month", "min", "num", "avg", "sum", "per", "usd", "rmb",
            "cny", "gdp", "cpi", "b2b", "b2c", "c2c", "to b", "to c", "tob", "toc", "saas", "paas", "iaas",
            "os", "ip", "ui", "ux", "bd", "pr", "qa", "qc", "rd", "op", "ops", "fe",
            "ios", "mac", "win", "windows", "office", "word", "excel", "ppt", "phone", "address"
    ));

    private static final String AI_SYSTEM_PROMPT = """
            你是「择栖 ZeQi」全行业求职决策工作台的行业技能词库策展助手，服务全行业普通求职者（不局限于程序员）。
            你的任务是从给定的「本地已采集岗位 JD 脱敏样本」与「本地初筛高频词」中，提炼当前行业真正有区分度、但尚未收录到内置词库的新兴硬技能、行业工具软件、专业方法论或职业资格证书。

            【必须严格遵守的硬约束】
            1. 严格零编造：只能提炼在给定岗位样本中真实出现的技能/工具/证书词，严禁凭空想象样本之外的词。
            2. 严禁泛词与福利词：禁止输出「沟通能力」「责任心」「抗压」「双休」「五险一金」「本科」「3年经验」「销售」「运营」等无区分度词。
            3. 优先识别“归并为已有词条的别名”：如果某个新词实质是已有标准词的同义简称/子工具（如某平台投流工具属于电商运营/投流），请将 suggestedAction 设为 "MERGE_ALIAS" 并填出对应的 targetSkillKey；否则设为 "NEW_SKILL"。
            4. 行业大类 code 必须严格从给定列表里选取，不可自造大类。
            5. 仅输出单个合法 JSON 对象，不要包含任何 Markdown 代码块之外的多余解释。
            """;

    private static final String AI_REPAIR_PROMPT = """
            你是严格的 JSON 修复器。请将损坏的模型输出修复为单个严格合法的 JSON 对象，保持原意、不编造新技能，仅输出纯 JSON。
            """;

    private final SkillCatalogService skillCatalogService;
    private final PlatformJobAdapterRegistry adapterRegistry;
    private final BossService bossService;
    private final JobTrackService jobTrackService;
    private final ConfigService configService;
    private volatile LlmCaller llmCaller;
    private volatile boolean customCallerInjected;

    @Autowired
    public SkillDiscoveryService(
            SkillCatalogService skillCatalogService,
            @Autowired(required = false) PlatformJobAdapterRegistry adapterRegistry,
            @Autowired(required = false) BossService bossService,
            @Autowired(required = false) JobTrackService jobTrackService,
            @Autowired(required = false) AiService aiService,
            @Autowired(required = false) ConfigService configService
    ) {
        this.skillCatalogService = skillCatalogService;
        this.adapterRegistry = adapterRegistry;
        this.bossService = bossService;
        this.jobTrackService = jobTrackService;
        this.configService = configService;
        this.llmCaller = aiService != null ? aiService::sendChatCompletion : null;
        this.customCallerInjected = false;
    }

    public void setLlmCallerForTesting(LlmCaller caller) {
        this.llmCaller = caller;
        this.customCallerInjected = (caller != null);
    }

    public boolean isAiConfigured() {
        if (customCallerInjected && llmCaller != null) {
            return true;
        }
        if (configService == null || llmCaller == null) {
            return false;
        }
        return isNonBlank(configService.getConfigValue("BASE_URL"))
                && isNonBlank(configService.getConfigValue("API_KEY"))
                && isNonBlank(configService.getConfigValue("MODEL"));
    }

    public SkillDiscoveryResponse discoverFromLocalJobs(SkillDiscoveryRequest req) {
        String platformParam = req != null && req.getPlatform() != null ? req.getPlatform().trim().toLowerCase(Locale.ROOT) : "all";
        Long trackId = req != null ? req.getTrackId() : null;
        boolean wantAi = req != null && req.isUseAi();
        int limit = req != null && req.getLimit() != null
                ? Math.max(5, Math.min(MAX_LIMIT, req.getLimit()))
                : DEFAULT_LIMIT;

        List<BossJobDataEntity> jobs = loadScopedJobs(platformParam, trackId);
        return discoverFromJobs(jobs, wantAi, limit);
    }

    /** 便于单元测试直接传入岗位集合进行发现校验 */
    public SkillDiscoveryResponse discoverFromJobs(List<BossJobDataEntity> jobs, boolean wantAi, int limit) {
        List<BossJobDataEntity> safeJobs = jobs != null ? jobs : List.of();
        int effectiveLimit = Math.max(5, Math.min(MAX_LIMIT, limit > 0 ? limit : DEFAULT_LIMIT));
        boolean aiConfigured = isAiConfigured();

        List<SkillCatalogEntryDto> allEntries = skillCatalogService != null
                ? skillCatalogService.buildMergedEntries()
                : CrossIndustrySkillCatalog.builtinSkills().stream()
                        .map(d -> SkillCatalogEntryDto.builder()
                                .skillKey(d.skillKey())
                                .canonical(d.canonical())
                                .category(d.category())
                                .categoryLabel(d.categoryLabel())
                                .aliases(d.aliases())
                                .enabled(d.enabled())
                                .builtin(true)
                                .build())
                        .toList();

        // 已收录（含已停用）术语全集，避免把已存在或用户主动停用的词重复推荐
        Set<String> existingTermsLower = new HashSet<>();
        for (SkillCatalogEntryDto entry : allEntries) {
            existingTermsLower.add(entry.getCanonical().toLowerCase(Locale.ROOT));
            for (String a : entry.getAliases()) {
                existingTermsLower.add(a.toLowerCase(Locale.ROOT));
            }
        }

        if (safeJobs.isEmpty()) {
            return SkillDiscoveryResponse.builder()
                    .success(true)
                    .mode("LOCAL_RULE")
                    .aiConfigured(aiConfigured)
                    .aiUsed(false)
                    .scannedJobCount(0)
                    .jdValidCount(0)
                    .candidates(List.of())
                    .message("当前筛选范围内还没有已采集的岗位数据；请先采集一批岗位后再回来发现行业新词。")
                    .build();
        }

        int jdValidCount = 0;
        for (BossJobDataEntity job : safeJobs) {
            if (hasEffectiveContent(job)) jdValidCount++;
        }

        List<SkillDiscoveryCandidateDto> localCandidates = runLocalRuleDiscovery(
                safeJobs, jdValidCount, allEntries, existingTermsLower, effectiveLimit
        );

        if (!wantAi) {
            String msg = localCandidates.isEmpty()
                    ? String.format("已扫描 %d 条本地岗位（有效 JD %d 条），暂未发现明显遗漏的高频新技能词。", safeJobs.size(), jdValidCount)
                    : String.format("已基于本机规则扫描 %d 条岗位（有效 JD %d 条），发现 %d 个尚未收录的候选技能词。",
                            safeJobs.size(), jdValidCount, localCandidates.size());
            return SkillDiscoveryResponse.builder()
                    .success(true)
                    .mode("LOCAL_RULE")
                    .aiConfigured(aiConfigured)
                    .aiUsed(false)
                    .scannedJobCount(safeJobs.size())
                    .jdValidCount(jdValidCount)
                    .candidates(localCandidates)
                    .message(msg)
                    .build();
        }

        if (!aiConfigured) {
            return SkillDiscoveryResponse.builder()
                    .success(true)
                    .mode("LOCAL_RULE")
                    .aiConfigured(false)
                    .aiUsed(false)
                    .aiFallbackReason("当前未配置外部大模型 API，已自动使用 0-Key 本机规则完成候选新词扫描。")
                    .scannedJobCount(safeJobs.size())
                    .jdValidCount(jdValidCount)
                    .candidates(localCandidates)
                    .message(String.format("未配置大模型，已自动改用本机规则扫描 %d 条岗位，发现 %d 个候选词。",
                            safeJobs.size(), localCandidates.size()))
                    .build();
        }

        try {
            List<SkillDiscoveryCandidateDto> aiCandidates = runAiDiscovery(
                    safeJobs, jdValidCount, allEntries, existingTermsLower, localCandidates, effectiveLimit
            );
            if (aiCandidates.isEmpty()) {
                return SkillDiscoveryResponse.builder()
                        .success(true)
                        .mode("LOCAL_RULE")
                        .aiConfigured(true)
                        .aiUsed(false)
                        .aiFallbackReason("大模型未从样本中提炼出可回源核验的新词，已展示本机规则发现结果。")
                        .scannedJobCount(safeJobs.size())
                        .jdValidCount(jdValidCount)
                        .candidates(localCandidates)
                        .message(String.format("已回退至本机规则结果，共发现 %d 个候选技能词。", localCandidates.size()))
                        .build();
            }
            return SkillDiscoveryResponse.builder()
                    .success(true)
                    .mode("AI_ASSISTED")
                    .aiConfigured(true)
                    .aiUsed(true)
                    .scannedJobCount(safeJobs.size())
                    .jdValidCount(jdValidCount)
                    .candidates(aiCandidates)
                    .message(String.format("AI 已结合 %d 条脱敏岗位样本提炼出 %d 个高区分度候选词（全部通过本地岗位回源核验）。",
                            Math.min(safeJobs.size(), AI_MAX_SAMPLE_JDS), aiCandidates.size()))
                    .build();
        } catch (Exception e) {
            log.warn("AI 候选新词提炼失败，自动降级为本机规则结果: {}", e.getMessage());
            String reason = "大模型提炼暂时不可用（" + safeShort(e.getMessage(), 80) + "），已自动展示 0-Key 本机规则发现结果。";
            return SkillDiscoveryResponse.builder()
                    .success(true)
                    .mode("LOCAL_RULE")
                    .aiConfigured(true)
                    .aiUsed(false)
                    .aiFallbackReason(reason)
                    .scannedJobCount(safeJobs.size())
                    .jdValidCount(jdValidCount)
                    .candidates(localCandidates)
                    .message(String.format("已自动降级为本机规则扫描 %d 条岗位，发现 %d 个候选词。",
                            safeJobs.size(), localCandidates.size()))
                    .build();
        }
    }

    // ==================== 0-Key 本机规则发现引擎 ====================

    private static final class CandidateBucket {
        final String keyLower;
        final Map<String, Integer> surfaceCounts = new LinkedHashMap<>();
        int labelHits = 0;
        int jdHits = 0;
        int totalJobHits = 0;
        final LinkedHashSet<String> sampleTitles = new LinkedHashSet<>();
        final Map<String, Integer> categoryVotes = new LinkedHashMap<>();

        CandidateBucket(String keyLower) {
            this.keyLower = keyLower;
        }

        void record(String surface, boolean fromLabel, String jobTitle, String inferredCategory) {
            surfaceCounts.merge(surface, 1, Integer::sum);
            if (fromLabel) labelHits++;
            else jdHits++;
            totalJobHits++;
            if (jobTitle != null && !jobTitle.isBlank() && sampleTitles.size() < 3) {
                sampleTitles.add(jobTitle.trim());
            }
            if (inferredCategory != null) {
                categoryVotes.merge(inferredCategory, 1, Integer::sum);
            }
        }

        String bestSurface() {
            return surfaceCounts.entrySet().stream()
                    .max(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue)
                            .thenComparingInt(e -> hasUpperCase(e.getKey()) ? 1 : 0))
                    .map(Map.Entry::getKey)
                    .orElse(keyLower);
        }

        String bestCategory() {
            return categoryVotes.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .map(Map.Entry::getKey)
                    .orElse(CrossIndustrySkillCatalog.CAT_GENERAL);
        }

        double rankScore() {
            // 平台原生 job_labels 权重更高，其次是 JD 句式与多岗频次
            return totalJobHits * 10.0 + labelHits * 4.5 + Math.min(jdHits, totalJobHits) * 1.5;
        }
    }

    private List<SkillDiscoveryCandidateDto> runLocalRuleDiscovery(
            List<BossJobDataEntity> jobs,
            int jdValidCount,
            List<SkillCatalogEntryDto> allEntries,
            Set<String> existingTermsLower,
            int limit
    ) {
        Map<String, CandidateBucket> buckets = new LinkedHashMap<>();
        int denom = Math.max(1, jdValidCount > 0 ? jdValidCount : jobs.size());

        for (BossJobDataEntity job : jobs) {
            if (!hasEffectiveContent(job)) continue;
            String title = safe(job.getJobName());
            String jd = candidateText(job.getJobDescription());
            List<String> labels = PreScreenScoringService.parseStringList(job.getJobLabels());
            String inferredCat = inferCategoryFromJob(title, safe(job.getIndustry()), jd);

            // 单岗内去重：同一个词在一条岗位里只记一次 jobCount
            Map<String, Boolean> seenInJob = new LinkedHashMap<>();

            // 1. 优先提取平台原生 job_labels（高信噪比）
            for (String rawLabel : labels) {
                String clean = cleanCandidateTerm(candidateText(rawLabel));
                if (!isValidCandidate(clean, existingTermsLower, true)) continue;
                String key = clean.toLowerCase(Locale.ROOT);
                if (!seenInJob.containsKey(key)) {
                    seenInJob.put(key, true);
                    buckets.computeIfAbsent(key, CandidateBucket::new)
                            .record(clean, true, title, inferredCat);
                }
            }

            // 2. 提取 JD 技能句式短语
            if (!jd.isEmpty()) {
                Matcher clauseMatcher = SKILL_CLAUSE_PATTERN.matcher(jd);
                while (clauseMatcher.find()) {
                    String segment = clauseMatcher.group(1);
                    for (String piece : segment.split("[、,，/\\\\|&＆及和与()（）【】\\[\\]：:·\\s]+")) {
                        String trimmed = trimLeadingTrailingFillers(piece);
                        String clean = cleanCandidateTerm(trimmed);
                        if (!isValidCandidate(clean, existingTermsLower, false)) continue;
                        String key = clean.toLowerCase(Locale.ROOT);
                        if (!seenInJob.containsKey(key)) {
                            seenInJob.put(key, false);
                            buckets.computeIfAbsent(key, CandidateBucket::new)
                                    .record(clean, false, title, inferredCat);
                        }
                    }
                }

                // 3. 提取职业资格证书
                Matcher certMatcher = CERT_PATTERN.matcher(jd);
                while (certMatcher.find()) {
                    String clean = cleanCandidateTerm(certMatcher.group(1));
                    if (!isValidCandidate(clean, existingTermsLower, true)) continue;
                    String key = clean.toLowerCase(Locale.ROOT);
                    if (!seenInJob.containsKey(key)) {
                        seenInJob.put(key, false);
                        buckets.computeIfAbsent(key, CandidateBucket::new)
                                .record(clean, false, title, inferredCat);
                    }
                }

                // 4. 提取专业英文/混排工具术语
                Matcher asciiMatcher = ASCII_TERM_PATTERN.matcher(jd);
                while (asciiMatcher.find()) {
                    String clean = cleanCandidateTerm(asciiMatcher.group(1));
                    if (!isValidAsciiCandidate(clean, existingTermsLower)) continue;
                    String key = clean.toLowerCase(Locale.ROOT);
                    if (!seenInJob.containsKey(key)) {
                        seenInJob.put(key, false);
                        buckets.computeIfAbsent(key, CandidateBucket::new)
                                .record(clean, false, title, inferredCat);
                    }
                }
            }
        }

        int minHits = jobs.size() >= 6 ? 2 : 1;
        List<CandidateBucket> sorted = buckets.values().stream()
                .filter(b -> b.totalJobHits >= minHits || (b.labelHits >= 1 && jobs.size() < 6))
                .sorted(Comparator.comparingDouble(CandidateBucket::rankScore).reversed()
                        .thenComparing(b -> b.keyLower))
                .toList();

        // 若严格门槛下条数很少，补充高质量 job_labels 1 次命中项
        if (sorted.size() < Math.min(8, limit) && minHits > 1) {
            LinkedHashMap<String, CandidateBucket> expanded = new LinkedHashMap<>();
            for (CandidateBucket b : sorted) expanded.put(b.keyLower, b);
            buckets.values().stream()
                    .filter(b -> !expanded.containsKey(b.keyLower) && b.labelHits >= 1)
                    .sorted(Comparator.comparingDouble(CandidateBucket::rankScore).reversed())
                    .limit(Math.max(0, Math.min(12, limit) - expanded.size()))
                    .forEach(b -> expanded.put(b.keyLower, b));
            sorted = new ArrayList<>(expanded.values());
        }

        List<SkillCatalogEntryDto> enabledEntries = allEntries.stream().filter(SkillCatalogEntryDto::isEnabled).toList();
        List<SkillDiscoveryCandidateDto> result = new ArrayList<>();
        for (CandidateBucket b : sorted) {
            if (result.size() >= limit) break;
            String surface = b.bestSurface();
            String cat = b.bestCategory();
            SkillCatalogEntryDto mergeHint = findMergeTargetHint(surface, enabledEntries);
            String action = mergeHint != null ? "MERGE_ALIAS" : "NEW_SKILL";
            String source = b.labelHits > 0 ? "JOB_LABELS" : "JD_TEXT";
            double pct = Math.round(b.totalJobHits * 1000.0 / denom) / 10.0;
            String reason = b.labelHits > 0
                    ? String.format("在 %d 个岗位的平台标签/描述中出现（覆盖 %.1f%%）", b.totalJobHits, pct)
                    : String.format("在 %d 份岗位 JD 要求中被反复提及（覆盖 %.1f%%）", b.totalJobHits, pct);
            if (mergeHint != null) {
                reason += "；与已有「" + mergeHint.getCanonical() + "」高度相关，可归并为同义别名";
            }

            result.add(SkillDiscoveryCandidateDto.builder()
                    .term(surface)
                    .suggestedCategory(mergeHint != null ? mergeHint.getCategory() : cat)
                    .suggestedCategoryLabel(CrossIndustrySkillCatalog.categoryLabel(mergeHint != null ? mergeHint.getCategory() : cat))
                    .jobCount(b.totalJobHits)
                    .coveragePct(pct)
                    .source(source)
                    .sampleJobTitles(new ArrayList<>(b.sampleTitles))
                    .suggestedAction(action)
                    .suggestedTargetKey(mergeHint != null ? mergeHint.getSkillKey() : null)
                    .suggestedTargetCanonical(mergeHint != null ? mergeHint.getCanonical() : null)
                    .suggestedAliases(List.of(surface.toLowerCase(Locale.ROOT)))
                    .reason(reason)
                    .build());
        }
        return result;
    }

    // ==================== 可选 AI 候选提炼（带严格本地回源核验） ====================

    private List<SkillDiscoveryCandidateDto> runAiDiscovery(
            List<BossJobDataEntity> jobs,
            int jdValidCount,
            List<SkillCatalogEntryDto> allEntries,
            Set<String> existingTermsLower,
            List<SkillDiscoveryCandidateDto> localCandidates,
            int limit
    ) {
        List<BossJobDataEntity> sampled = selectRepresentativeJobs(jobs, AI_MAX_SAMPLE_JDS);
        if (sampled.isEmpty()) {
            return List.of();
        }

        StringBuilder userPrompt = new StringBuilder();
        userPrompt.append("【可选行业大类（code -> 中文名）】\n");
        for (String code : CrossIndustrySkillCatalog.managedCategories()) {
            userPrompt.append("- ").append(code).append(" : ").append(CrossIndustrySkillCatalog.categoryLabel(code)).append("\n");
        }

        userPrompt.append("\n【当前词库已有代表词条（供判断是否建议合并为已有词别名，格式：skillKey | canonical | category）】\n");
        List<SkillCatalogEntryDto> enabledEntries = allEntries.stream().filter(SkillCatalogEntryDto::isEnabled).toList();
        for (SkillCatalogEntryDto e : enabledEntries) {
            userPrompt.append(e.getSkillKey()).append(" | ").append(redactField(e.getCanonical())).append(" | ").append(e.getCategory()).append("\n");
        }

        if (!localCandidates.isEmpty()) {
            userPrompt.append("\n【本机规则初筛出的未收录高频候选词参考】\n");
            for (SkillDiscoveryCandidateDto c : localCandidates.stream().limit(25).toList()) {
                userPrompt.append("- ").append(redactField(c.getTerm())).append("（出现 ").append(c.getJobCount()).append(" 岗）\n");
            }
        }

        userPrompt.append("\n【本地岗位脱敏样本（共 ").append(sampled.size()).append(" 条）】\n");
        int idx = 1;
        for (BossJobDataEntity job : sampled) {
            String title = redactField(job.getJobName());
            String industry = redactField(job.getIndustry());
            List<String> labels = PreScreenScoringService.parseStringList(job.getJobLabels()).stream()
                    .limit(8).map(SkillDiscoveryService::redactField).toList();
            String jd = redactField(job.getJobDescription());
            if (jd.length() > AI_MAX_SNIPPET_CHARS) {
                jd = jd.substring(0, AI_MAX_SNIPPET_CHARS) + "...";
            }
            userPrompt.append(idx++).append(". 岗位：").append(title);
            if (!industry.isEmpty()) userPrompt.append(" | 行业：").append(industry);
            if (!labels.isEmpty()) userPrompt.append(" | 标签：").append(String.join("、", labels));
            if (!jd.isEmpty()) userPrompt.append("\n   JD：").append(jd.replace('\n', ' '));
            userPrompt.append("\n");
        }

        userPrompt.append("""

                请从以上样本中提炼 6~20 个尚未被现有词库覆盖的真正有价值的硬技能、行业软件工具或职业证书，严格输出如下 JSON 格式：
                {
                  "candidates": [
                    {
                      "term": "建议展示词（2~20字）",
                      "category": "必须是上方列出的大类 code 之一",
                      "suggestedAction": "NEW_SKILL 或 MERGE_ALIAS",
                      "targetSkillKey": "仅当 suggestedAction=MERGE_ALIAS 时填写上方已有的 skillKey，否则留空字符串",
                      "aliases": ["真实出现在样本中的同义简称或原文词（小写）"],
                      "reason": "1句人话说明为什么值得收录或为什么归并"
                    }
                  ]
                }
                """);

        AiService.AiChatResult res = llmCaller.call(
                AI_SYSTEM_PROMPT, ResumeSanitizer.sanitize(userPrompt.toString()), true, AI_TIMEOUT_SECONDS);
        if (res == null || res.content() == null || res.content().isBlank()) {
            throw new IllegalStateException("模型返回为空");
        }

        JSONObject root = parseJsonWithRepair(res.content());
        JSONArray arr = root.optJSONArray("candidates");
        if (arr == null || arr.isEmpty()) {
            return List.of();
        }

        Map<String, SkillCatalogEntryDto> enabledByKey = new LinkedHashMap<>();
        for (SkillCatalogEntryDto e : enabledEntries) {
            enabledByKey.put(e.getSkillKey(), e);
        }

        // 预先准备每条岗位的检索文本（用于严格本地回源核验）
        List<GroundingJob> jobHaystacks = new ArrayList<>(jobs.size());
        for (BossJobDataEntity job : jobs) {
            if (!hasEffectiveContent(job)) continue;
            List<String> labels = PreScreenScoringService.parseStringList(job.getJobLabels()).stream()
                    .map(SkillDiscoveryService::candidateText).toList();
            String text = candidateText(job.getJobName()) + " " + candidateText(job.getJobDescription()) + " " + String.join(" ", labels);
            jobHaystacks.add(new GroundingJob(safe(job.getJobName()), text, text.toLowerCase(Locale.ROOT)));
        }
        int denom = Math.max(1, jdValidCount > 0 ? jdValidCount : jobHaystacks.size());

        List<SkillDiscoveryCandidateDto> verified = new ArrayList<>();
        Set<String> seenTerms = new HashSet<>();
        for (int i = 0; i < arr.length() && verified.size() < limit; i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String term = SkillCatalogService.sanitizeTerm(candidateText(obj.optString("term", "")), 32);
            if (term.length() < 2) continue;
            if (existingTermsLower.contains(term.toLowerCase(Locale.ROOT))) continue;
            if (NOISE_PATTERN.matcher(term).matches() || STOP_TERMS.contains(term.toLowerCase(Locale.ROOT))) continue;

            List<String> rawAliases = new ArrayList<>();
            JSONArray aliasArr = obj.optJSONArray("aliases");
            if (aliasArr != null) {
                for (int j = 0; j < aliasArr.length(); j++) {
                    String a = SkillCatalogService.sanitizeTerm(candidateText(aliasArr.optString(j, "")), 32).toLowerCase(Locale.ROOT);
                    if (a.length() >= 2 && !existingTermsLower.contains(a) && !NOISE_PATTERN.matcher(a).matches()) {
                        rawAliases.add(a);
                    }
                }
            }
            LinkedHashSet<String> checkTerms = new LinkedHashSet<>();
            checkTerms.add(term.toLowerCase(Locale.ROOT));
            checkTerms.addAll(rawAliases);

            // 严格回源核验：必须在本地实际岗位中至少命中 1 次
            int hitJobs = 0;
            LinkedHashSet<String> sampleTitles = new LinkedHashSet<>();
            Map<String, String> groundedTerms = new LinkedHashMap<>();
            for (GroundingJob job : jobHaystacks) {
                boolean matchedJob = false;
                for (String ct : checkTerms) {
                    if (PreScreenScoringService.matchesTerm(job.lowerText(), ct)) {
                        matchedJob = true;
                        groundedTerms.putIfAbsent(ct, job.text());
                    }
                }
                if (matchedJob) {
                    hitJobs++;
                    if (sampleTitles.size() < 3 && !job.title().isBlank()) {
                        sampleTitles.add(job.title());
                    }
                }
            }
            if (hitJobs == 0) {
                // 过滤模型凭空想象的未命中词
                continue;
            }
            // 优先保留命中的标准名称；名称未命中时，仅推荐实际出现的原文术语。
            String groundedName = checkTerms.stream().filter(groundedTerms::containsKey).findFirst().orElseThrow();
            if (!seenTerms.add(groundedName)) continue;
            String displayTerm = CrossIndustrySkillCatalog.extractOriginalSurface(groundedTerms.get(groundedName), groundedName);

            String rawAction = obj.optString("suggestedAction", "NEW_SKILL").trim().toUpperCase(Locale.ROOT);
            String targetKey = obj.optString("targetSkillKey", "").trim();
            SkillCatalogEntryDto target = "MERGE_ALIAS".equals(rawAction) ? enabledByKey.get(targetKey) : null;
            String action = target != null ? "MERGE_ALIAS" : "NEW_SKILL";

            String rawCat = obj.optString("category", "").trim().toUpperCase(Locale.ROOT);
            String category = target != null
                    ? target.getCategory()
                    : (CrossIndustrySkillCatalog.isManagedCategory(rawCat) ? rawCat : CrossIndustrySkillCatalog.CAT_GENERAL);

            String reason = SkillCatalogService.sanitizeTerm(obj.optString("reason", ""), 120);
            if (reason.isEmpty()) {
                reason = String.format("AI 从岗位样本中提炼，实际命中 %d 个岗位", hitJobs);
            }

            verified.add(SkillDiscoveryCandidateDto.builder()
                    .term(displayTerm)
                    .suggestedCategory(category)
                    .suggestedCategoryLabel(CrossIndustrySkillCatalog.categoryLabel(category))
                    .jobCount(hitJobs)
                    .coveragePct(Math.round(hitJobs * 1000.0 / denom) / 10.0)
                    .source("AI_EXTRACTED")
                    .sampleJobTitles(new ArrayList<>(sampleTitles))
                    .suggestedAction(action)
                    .suggestedTargetKey(target != null ? target.getSkillKey() : null)
                    .suggestedTargetCanonical(target != null ? target.getCanonical() : null)
                    .suggestedAliases(List.copyOf(groundedTerms.keySet()))
                    .reason(reason)
                    .build());
        }

        verified.sort(Comparator.comparingInt(SkillDiscoveryCandidateDto::getJobCount).reversed()
                .thenComparing(SkillDiscoveryCandidateDto::getTerm));
        return verified;
    }

    private record GroundingJob(String title, String text, String lowerText) {}

    private JSONObject parseJsonWithRepair(String raw) {
        String extracted = extractJsonObject(raw);
        if (extracted != null) {
            try {
                return new JSONObject(extracted);
            } catch (Exception ignore) {}
        }
        AiService.AiChatResult repaired = llmCaller.call(
                AI_REPAIR_PROMPT,
                ResumeSanitizer.sanitize("请修复以下输出为严格 JSON 对象：\n" + redactField(raw)),
                true,
                AI_REPAIR_TIMEOUT_SECONDS
        );
        if (repaired != null && repaired.content() != null) {
            String fixed = extractJsonObject(repaired.content());
            if (fixed != null) {
                return new JSONObject(fixed);
            }
        }
        throw new IllegalStateException("模型输出无法解析为有效 JSON");
    }

    private static String extractJsonObject(String raw) {
        if (raw == null) return null;
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return raw.substring(start, end + 1);
        }
        return null;
    }

    // ==================== 岗位加载与归类辅助 ====================

    private List<BossJobDataEntity> loadScopedJobs(String platformParam, Long trackId) {
        var trackEntity = trackId != null && trackId > 0 && jobTrackService != null
                ? jobTrackService.getTrackEntityById(trackId) : null;
        if (trackId != null && trackEntity == null) {
            throw new IllegalArgumentException("该求职方向已不存在，请重新选择扫描范围");
        }

        List<String> platforms;
        if (platformParam == null || platformParam.isBlank() || "all".equalsIgnoreCase(platformParam)) {
            platforms = List.of(
                    ScoringModels.PLATFORM_BOSS,
                    ScoringModels.PLATFORM_ZHILIAN,
                    ScoringModels.PLATFORM_LIEPIN,
                    ScoringModels.PLATFORM_JOB51
            );
        } else {
            platforms = List.of(ScoringModels.normalizePlatform(platformParam));
        }

        List<BossJobDataEntity> collected = new ArrayList<>();
        for (String pf : platforms) {
            if (adapterRegistry != null && adapterRegistry.find(pf).isPresent()) {
                collected.addAll(adapterRegistry.listScoringViews(pf));
            } else if (ScoringModels.PLATFORM_BOSS.equals(pf) && bossService != null) {
                collected.addAll(bossService.listAllBossJobs());
            }
        }

        if (trackEntity != null) {
            var profile = jobTrackService.getProfileForTrack(trackId);
            long defaultTrackId = jobTrackService.resolveTrackIdOrDefault(null);
            List<String> trackKws = JobTrackService.resolveTrackKeywords(trackEntity, profile);
            collected = collected.stream()
                    .filter(j -> JobTrackService.jobBelongsToTrack(j, trackId, defaultTrackId, trackKws))
                    .toList();
        }
        return collected;
    }

    private static List<BossJobDataEntity> selectRepresentativeJobs(List<BossJobDataEntity> jobs, int maxCount) {
        List<BossJobDataEntity> withJd = jobs.stream()
                .filter(j -> safe(j.getJobDescription()).length() >= 30 || !PreScreenScoringService.parseStringList(j.getJobLabels()).isEmpty())
                .toList();
        if (withJd.size() <= maxCount) return withJd;
        List<BossJobDataEntity> sampled = new ArrayList<>(maxCount);
        double step = (double) withJd.size() / maxCount;
        for (int i = 0; i < maxCount; i++) {
            int idx = Math.min(withJd.size() - 1, (int) Math.floor(i * step));
            sampled.add(withJd.get(idx));
        }
        return sampled;
    }

    private static SkillCatalogEntryDto findMergeTargetHint(String candidate, List<SkillCatalogEntryDto> enabledEntries) {
        String lower = candidate.toLowerCase(Locale.ROOT);
        if (lower.length() < 3) return null;
        for (SkillCatalogEntryDto entry : enabledEntries) {
            for (String alias : entry.getAliases()) {
                if (alias.length() < 2) continue;
                if (lower.equals(alias)) return entry;
                // 例如 "千川投流" 包含已有别名 "千川"，或 "广联达算量" 包含 "广联达"
                if (lower.length() >= alias.length() + 1 && lower.contains(alias) && (containsHan(alias) || alias.length() >= 3)) {
                    return entry;
                }
            }
        }
        return null;
    }

    private static String inferCategoryFromJob(String title, String industry, String jd) {
        String text = (title + " " + industry + " " + (jd.length() > 160 ? jd.substring(0, 160) : jd)).toLowerCase(Locale.ROOT);
        if (containsAny(text, "临床", "医药", "制药", "药师", "医师", "护士", "医疗器械", "生物", "基因", "口腔", "医美", "医院")) {
            return CrossIndustrySkillCatalog.CAT_MEDICAL_HEALTH;
        }
        if (containsAny(text, "教师", "教研", "老师", "讲师", "助教", "学管", "班主任", "留学", "考研", "出版", "图书编辑", "翻译")) {
            return CrossIndustrySkillCatalog.CAT_EDUCATION_CONTENT;
        }
        if (containsAny(text, "外贸", "国际贸易", "货代", "单证", "报关", "门店", "督导", "买手", "酒店", "文旅", "餐饮", "物业", "招商")) {
            return CrossIndustrySkillCatalog.CAT_TRADE_SERVICE;
        }
        if (containsAny(text, "财务", "会计", "出纳", "税务", "审计", "法务", "合规", "证券", "基金", "银行", "保险", "投融资", "风控")) {
            return CrossIndustrySkillCatalog.CAT_FINANCE_LEGAL;
        }
        if (containsAny(text, "hr", "人事", "招聘", "薪酬", "绩效", "行政", "总助", "董秘", "ehs")) {
            return CrossIndustrySkillCatalog.CAT_HR_ADMIN;
        }
        if (containsAny(text, "设计", "ui", "ux", "视觉", "美工", "剪辑", "编导", "摄影", "三维", "原画", "室内", "打版", "建筑设计")) {
            return CrossIndustrySkillCatalog.CAT_DESIGN_MEDIA;
        }
        if (containsAny(text, "供应链", "采购", "仓储", "物流", "生产", "工艺", "质量", "机械", "结构", "电气", "嵌入式", "硬件", "建筑", "土木", "造价", "暖通", "化工", "新能源")) {
            return CrossIndustrySkillCatalog.CAT_ENGINEERING_SUPPLY;
        }
        if (containsAny(text, "开发", "研发", "架构", "算法", "后端", "前端", "全栈", "运维", "测试开发", "大模型", "ai工程师", "数据开发")) {
            return CrossIndustrySkillCatalog.CAT_TECH_AI;
        }
        if (containsAny(text, "产品", "运营", "电商", "跨境", "直播", "私域", "增长", "选品", "客服")) {
            return CrossIndustrySkillCatalog.CAT_PRODUCT_OPS;
        }
        if (containsAny(text, "市场", "品牌", "公关", "投放", "销售", "商务", "渠道", "售前", "招投标", "bd")) {
            return CrossIndustrySkillCatalog.CAT_MARKETING_SALES;
        }
        return CrossIndustrySkillCatalog.CAT_GENERAL;
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private static boolean hasEffectiveContent(BossJobDataEntity job) {
        if (job == null) return false;
        if (job.getJobDescription() != null && !job.getJobDescription().isBlank()) return true;
        return !PreScreenScoringService.parseStringList(job.getJobLabels()).isEmpty();
    }

    private static String redactField(String raw) {
        return ResumeSanitizer.sanitizeField(CONTACT_LINK_PATTERN.matcher(safe(raw)).replaceAll("[已脱敏链接]"));
    }

    private static String candidateText(String raw) {
        return REDACTED_VALUE_PATTERN.matcher(redactField(raw)).replaceAll(" ").trim();
    }

    private static String cleanCandidateTerm(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[\\p{Cntrl}]", " ")
                .replaceAll("^[\\s·•\\-—_.,，。、;；:：()（）\\[\\]【】\"'“”‘’]+", "")
                .replaceAll("[\\s·•\\-—_.,，。、;；:：()（）\\[\\]【】\"'“”‘’]+$", "")
                .replaceAll("\\s+", " ")
                .trim();
        return s;
    }

    private static String trimLeadingTrailingFillers(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceAll("^(?:各类|各种|常用|主流|至少一种|相关|基础|高级|熟练|精通|掌握|使用|了解|一定的|良好的|较强的|优秀的)+", "");
        s = s.replaceAll("(?:等工具|等软件|等系统|等平台|等框架|等技术|等相关|者优先|优先|均可|之一|经验|能力|操作|使用|技巧|知识|基础|水平|即可|为佳|更好)+$", "");
        return s.trim();
    }

    private static boolean isValidCandidate(String term, Set<String> existingTermsLower, boolean fromLabel) {
        if (term == null || term.length() < 2 || term.length() > (fromLabel ? 16 : 12)) return false;
        String lower = term.toLowerCase(Locale.ROOT);
        if (existingTermsLower.contains(lower)) return false;
        if (STOP_TERMS.contains(lower) || ASCII_STOP_TERMS.contains(lower)) return false;
        if (NOISE_PATTERN.matcher(term).matches()) return false;
        // 排除纯数字或含标点句子碎片
        if (term.matches("^[0-9.%+-]+$")) return false;
        if (term.contains("，") || term.contains("。") || term.contains("的") && term.length() > 6) return false;
        // 非标签提取的中文词，排除明显句子谓语碎片
        if (!fromLabel && containsAny(term, "负责", "完成", "配合", "协助", "确保", "能够", "需要", "要求", "并且", "或者", "以及", "通过", "进行", "开展", "保持", "具有", "以上")) {
            return false;
        }
        return true;
    }

    private static boolean isValidAsciiCandidate(String term, Set<String> existingTermsLower) {
        if (term == null || term.length() < 2 || term.length() > 18) return false;
        String lower = term.toLowerCase(Locale.ROOT);
        if (existingTermsLower.contains(lower) || ASCII_STOP_TERMS.contains(lower)) return false;
        if (NOISE_PATTERN.matcher(term).matches()) return false;
        if (term.matches("^[0-9.+-]+$")) return false;
        // 纯 2 字母缩写仅保留全大写（如 BI / HR 已被停用，保留如 AE / PR / UE / QA 已在停用表或词库）
        if (term.length() == 2 && !term.equals(term.toUpperCase(Locale.ROOT))) return false;
        // 排除普通全小写常见英文词（长度>=4且全小写、无数字/符号的大概率是普通英语正文，除非是明确产品名）
        if (term.matches("^[a-z]{2,3}$")) return false;
        return true;
    }

    private static boolean containsHan(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.UnicodeScript.of(s.charAt(i)) == Character.UnicodeScript.HAN) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasUpperCase(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isUpperCase(s.charAt(i))) return true;
        }
        return false;
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String safeShort(String s, int max) {
        if (s == null || s.isBlank()) return "未知原因";
        String clean = s.replaceAll("\\s+", " ").trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "...";
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
