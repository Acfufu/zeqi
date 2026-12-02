package com.zeqi.application.scoring.service;

import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.MarketInsightModels.*;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.service.AiService;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * M2-A：市场行情样本可选 AI 深度提炼服务（严格按需手动触发，0-Key 时不阻断任何核心大盘能力）。
 * <p>
 * 职责：
 * 1. 基于当前筛选与跨平台去重后的统计摘要 + 少量代表性脱敏 JD 片段，提炼词典之外的行业隐性要求；
 * 2. 结合求职者当前画像（脱敏，零联系方式），输出零编造的技能差距补强与简历突出建议；
 * 3. 联动本地 P25 / 中位数 / P75 薪资分位给出理性谈薪参考锚点，并在低样本（n < 30）时诚实声明局限性。
 */
@Slf4j
@Service
public class MarketSampleSummaryService {

    @FunctionalInterface
    public interface LlmCaller {
        AiService.AiChatResult call(String systemPrompt, String userPrompt, boolean expectJson, int timeoutSeconds);
    }

    private static final int AI_TIMEOUT_SECONDS = 75;
    private static final int AI_REPAIR_TIMEOUT_SECONDS = 40;
    private static final int MAX_SAMPLE_JDS = 12;
    private static final int MAX_JD_SNIPPET_CHARS = 320;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final String SYSTEM_PROMPT = """
            你是「择栖 ZeQi」本地求职决策工作台的市场行情分析参谋，服务对象覆盖全行业求职者（包括应届大学生、待业人员和在职看机会人群，不假定对方是程序员）。
            你的任务是基于提供的「本地市场统计摘要 + 代表性岗位 JD 样本 + 求职者目标画像」，提炼客观、克制、说人话的求职行情洞察与议价建议。

            【必须严格遵守的硬约束】
            1. 严格基于给定样本：只能依据提供的统计数字与 JD 样本发言，严禁凭空编造市场数据、大厂政策或不存在的岗位要求。
            2. 低样本诚实原则：当有效薪资样本数 < 30 时，必须在 sampleBasedDisclaimer 和 salaryNegotiationTips 中明确提醒「当前样本量偏少，分位仅供趋势观察，建议多采集几轮后再作为谈薪基准」。
            3. 零编造个人能力：给求职者的技能差距与简历建议必须基于其已有画像与市场差距，严禁教唆用户虚构项目、夸大年限或伪造量化数据。
            4. 跨行业说人话：避免堆砌程序员黑话，面向运营、产品、设计、财务、市场、人力、制造、技术或应届生都清晰易懂。
            5. 仅输出单个严格合法的 JSON 对象，不要包含 Markdown 代码块之外的任何多余解释。
            """;

    private static final String REPAIR_SYSTEM_PROMPT = """
            你是严格的 JSON 修复器。请将损坏的模型输出修复为单个严格合法的 JSON 对象，保留原有字段与内容，不要编造新信息，仅输出纯 JSON。
            """;

    private final MarketInsightService marketInsightService;
    private final ConfigService configService;
    private volatile LlmCaller llmCaller;
    private volatile boolean customCallerInjected;

    @Autowired
    public MarketSampleSummaryService(
            MarketInsightService marketInsightService,
            AiService aiService,
            ConfigService configService
    ) {
        this.marketInsightService = marketInsightService;
        this.configService = configService;
        this.llmCaller = aiService != null ? aiService::sendChatCompletion : null;
        this.customCallerInjected = false;
    }

    /** 便于单元测试注入自定义 LLM 桩 */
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

    /**
     * 按当前大盘筛选条件（支持单平台或跨多平台聚合 + trackId）按需生成 AI 样本趋势与隐性要求摘要。
     */
    public AiMarketSummaryDto summarizeMarketSamples(
            String platformOrAll,
            List<String> platforms,
            List<String> deliveryStatuses,
            String location,
            String experience,
            String degree,
            Double minK,
            Double maxK,
            String keyword,
            boolean filterHeadhunter,
            int windowDays,
            boolean includeInactive,
            String industry,
            String sourceKeyword,
            boolean includeFiltered,
            Long trackId
    ) {
        return summarizeMarketSamples(platformOrAll, platforms, deliveryStatuses, location, experience, degree,
                minK, maxK, keyword, filterHeadhunter, windowDays, includeInactive,
                industry, sourceKeyword, includeFiltered, trackId, null);
    }

    public AiMarketSummaryDto summarizeMarketSamples(
            String platformOrAll,
            List<String> platforms,
            List<String> deliveryStatuses,
            String location,
            String experience,
            String degree,
            Double minK,
            Double maxK,
            String keyword,
            boolean filterHeadhunter,
            int windowDays,
            boolean includeInactive,
            String industry,
            String sourceKeyword,
            boolean includeFiltered,
            Long trackId,
            String sourceFilter
    ) {
        boolean configured = isAiConfigured();
        if (!configured) {
            return AiMarketSummaryDto.builder()
                    .success(false)
                    .aiConfigured(false)
                    .message("当前未配置外部 AI 模型；所有市场图表与跨行业规则统计仍可 100% 离线使用。前往「设置」填入任意 OpenAI 兼容接口后，即可按需提炼 JD 隐性要求与议价要点。")
                    .implicitRequirements(List.of())
                    .skillGapAdvice(List.of())
                    .salaryNegotiationTips(List.of())
                    .build();
        }

        MarketInsightService.InsightSampleBundle bundle = marketInsightService.collectSampleBundle(
                platformOrAll, platforms, deliveryStatuses, location, experience, degree,
                minK, maxK, keyword, filterHeadhunter, windowDays, includeInactive,
                industry, sourceKeyword, includeFiltered, trackId, sourceFilter
        );
        return summarizeFromBundle(bundle.response(), bundle.sampledJobs(), bundle.profile());
    }

    /**
     * 纯内存分析入口，便于单元测试直接校验 Prompt 脱敏、低样本提示与 JSON 解析降级逻辑。
     */
    public AiMarketSummaryDto summarizeFromBundle(
            MarketInsightResponse insight,
            List<BossJobDataEntity> sampledJobs,
            PreferenceProfileDto profile
    ) {
        boolean configured = isAiConfigured();
        if (!configured) {
            return AiMarketSummaryDto.builder()
                    .success(false)
                    .aiConfigured(false)
                    .message("尚未配置外部 AI 模型")
                    .implicitRequirements(List.of())
                    .skillGapAdvice(List.of())
                    .salaryNegotiationTips(List.of())
                    .build();
        }
        if (insight == null || insight.getMeta() == null || insight.getMeta().getUniqueJobCount() <= 0) {
            return AiMarketSummaryDto.builder()
                    .success(false)
                    .aiConfigured(true)
                    .sampleCount(0)
                    .salaryValidCount(0)
                    .jdAnalyzedCount(0)
                    .confidenceLevel("NONE")
                    .message("当前筛选条件下暂无岗位样本，请放宽筛选或先采集几轮岗位后再提炼摘要。")
                    .implicitRequirements(List.of())
                    .skillGapAdvice(List.of())
                    .salaryNegotiationTips(List.of())
                    .build();
        }

        List<BossJobDataEntity> jdCandidates = selectRepresentativeJdJobs(sampledJobs, MAX_SAMPLE_JDS);
        String userPrompt = buildUserPrompt(insight, jdCandidates, profile);

        try {
            AiService.AiChatResult result = llmCaller.call(SYSTEM_PROMPT, userPrompt, true, AI_TIMEOUT_SECONDS);
            if (result == null || result.content() == null || result.content().isBlank()) {
                throw new IllegalStateException("AI 返回内容为空");
            }

            JSONObject root;
            try {
                root = AiService.extractJsonObject(result.content());
            } catch (Exception firstErr) {
                log.info("AI 市场摘要首次 JSON 解析失败，尝试 1 次 JSON 修复: {}", firstErr.getMessage());
                String repairPrompt = "以下输出无法解析为合法 JSON，请修复为纯 JSON 对象：\n\n"
                        + truncate(outboundText(result.content()), 6000);
                AiService.AiChatResult repaired = llmCaller.call(REPAIR_SYSTEM_PROMPT, repairPrompt, true, AI_REPAIR_TIMEOUT_SECONDS);
                if (repaired == null || repaired.content() == null || repaired.content().isBlank()) {
                    throw new IllegalStateException("JSON 修复返回为空");
                }
                root = AiService.extractJsonObject(repaired.content());
            }

            SampleMeta meta = insight.getMeta();
            SampleConfidence conf = meta.getConfidence();
            String confLevel = conf != null ? conf.getLevel() : "LOW";
            String marketTemperature = cleanText(root.opt("marketTemperature") instanceof String text ? text : "", 260);
            List<String> requirements = cleanBulletList(root.optJSONArray("implicitRequirements"), 5, 160);
            List<String> skillAdvice = cleanBulletList(root.optJSONArray("skillGapAdvice"), 4, 180);
            List<String> salaryTips = cleanBulletList(root.optJSONArray("salaryNegotiationTips"), 4, 180);
            if (marketTemperature.isBlank() && requirements.isEmpty() && skillAdvice.isEmpty() && salaryTips.isEmpty()) {
                throw new IllegalStateException("AI 未返回可用的行情摘要");
            }

            String disclaimer = cleanText(root.opt("sampleBasedDisclaimer") instanceof String text ? text : "", 240);
            if (conf == null || conf.isLowSampleWarning()) {
                disclaimer = "本摘要基于当前 " + meta.getUniqueJobCount() + " 个去重岗位（有效薪资 " + meta.getSalaryValidCount()
                        + " 岗）生成，样本仍在积累中，建议多采集几轮后再作为谈薪参考。";
            } else if (disclaimer.isBlank()) {
                disclaimer = "本摘要基于当前 " + meta.getUniqueJobCount() + " 个去重岗位（有效薪资 " + meta.getSalaryValidCount()
                        + " 岗，抽样阅读 " + jdCandidates.size() + " 份 JD）提炼，仅供参考。";
            }

            return AiMarketSummaryDto.builder()
                    .success(true)
                    .aiConfigured(true)
                    .message("已基于当前样本提炼市场趋势与隐性要求")
                    .marketTemperature(marketTemperature)
                    .implicitRequirements(requirements)
                    .skillGapAdvice(skillAdvice)
                    .salaryNegotiationTips(salaryTips)
                    .sampleBasedDisclaimer(disclaimer)
                    .modelUsed(result.modelUsed())
                    .generatedAt(LocalDateTime.now().format(TS_FMT))
                    .sampleCount(meta.getUniqueJobCount())
                    .salaryValidCount(meta.getSalaryValidCount())
                    .jdAnalyzedCount(jdCandidates.size())
                    .confidenceLevel(confLevel)
                    .build();
        } catch (Exception e) {
            log.warn("AI 市场样本摘要生成失败: {}", e.getMessage());
            return AiMarketSummaryDto.builder()
                    .success(false)
                    .aiConfigured(true)
                    .sampleCount(insight.getMeta().getUniqueJobCount())
                    .salaryValidCount(insight.getMeta().getSalaryValidCount())
                    .jdAnalyzedCount(jdCandidates.size())
                    .confidenceLevel(insight.getMeta().getConfidence() != null
                            ? insight.getMeta().getConfidence().getLevel() : "LOW")
                    .message("AI 市场趋势提炼暂时不可用（" + truncate(e.getMessage(), 120) + "），本地图表与统计不受影响，请稍后重试。")
                    .implicitRequirements(List.of())
                    .skillGapAdvice(List.of())
                    .salaryNegotiationTips(List.of())
                    .build();
        }
    }

    /**
     * 均匀抽样包含丰富 JD 的代表性岗位（尽量覆盖不同公司，避免同一家公司刷屏样本）。
     */
    static List<BossJobDataEntity> selectRepresentativeJdJobs(List<BossJobDataEntity> jobs, int maxCount) {
        if (jobs == null || jobs.isEmpty() || maxCount <= 0) {
            return List.of();
        }
        List<BossJobDataEntity> withJd = jobs.stream()
                .filter(j -> j != null && j.getJobDescription() != null && j.getJobDescription().trim().length() >= 25)
                .sorted((a, b) -> Integer.compare(
                        Math.min(1200, b.getJobDescription().length()),
                        Math.min(1200, a.getJobDescription().length())))
                .toList();
        if (withJd.isEmpty()) {
            return List.of();
        }

        List<BossJobDataEntity> picked = new ArrayList<>();
        LinkedHashSet<String> seenCompanies = new LinkedHashSet<>();
        for (BossJobDataEntity job : withJd) {
            String compKey = BossRecommendationService.normalizeCrossPlatformCompanyKey(job.getCompanyName());
            if (compKey.isBlank() || seenCompanies.add(compKey)) {
                picked.add(job);
                if (picked.size() >= maxCount) {
                    return picked;
                }
            }
        }
        for (BossJobDataEntity job : withJd) {
            if (!picked.contains(job)) {
                picked.add(job);
                if (picked.size() >= maxCount) {
                    break;
                }
            }
        }
        return picked;
    }

    static String buildUserPrompt(
            MarketInsightResponse insight,
            List<BossJobDataEntity> jdJobs,
            PreferenceProfileDto profile
    ) {
        SampleMeta meta = insight.getMeta();
        OverviewKpi kpi = insight.getKpi();
        SampleConfidence conf = meta.getConfidence();

        StringBuilder sb = new StringBuilder();
        sb.append("请基于以下本地求职市场样本与求职者画像，返回严格合法的 JSON 对象：\n");
        sb.append("""
                {
                  "marketTemperature": "60~140字：概括当前样本的招聘供给活跃度、主流薪资水位与竞争特点",
                  "implicitRequirements": ["3~5条：除常规技能词外，JD中反复出现的真实隐性门槛/业务场景/加分经历，每条不超过60字"],
                  "skillGapAdvice": ["2~4条：结合求职者已有画像与市场高频需求，给出零编造的简历突出点或短期补强方向"],
                  "salaryNegotiationTips": ["2~4条：结合P25/中位/P75薪资分位与求职者期望区间，给出具体可落地的报价区间与议价策略"],
                  "sampleBasedDisclaimer": "一句诚实的样本覆盖与置信度说明"
                }
                """);

        sb.append("\n【一、样本口径与置信度】\n");
        sb.append("- 数据来源：").append(safe(meta.getSourceLabel())).append('\n');
        sb.append("- 去重岗位数：").append(meta.getUniqueJobCount())
                .append("（在招 ").append(meta.getActiveJobCount())
                .append("，有效薪资 ").append(meta.getSalaryValidCount())
                .append("，含完整 JD ").append(meta.getJdValidCount()).append("）\n");
        if (meta.isCrossPlatform() && meta.getCrossPlatformMergedCount() > 0) {
            sb.append("- 跨平台去重合并：").append(meta.getCrossPlatformMergedCount()).append(" 条重复挂牌\n");
        }
        if (conf != null) {
            sb.append("- 样本置信度：").append(conf.getLabel())
                    .append("（").append(conf.getLevel()).append("，")
                    .append(conf.isLowSampleWarning() ? "低于 30 条基准，请明确标注谨慎参考" : "达到参考基准")
                    .append("）\n");
        }

        sb.append("\n【二、薪资与市场结构统计】\n");
        if (kpi != null && kpi.getSalaryMedianK() != null) {
            sb.append(String.format(Locale.ROOT,
                    "- 挂牌月薪分位：P25=%.1fK / 中位数=%.1fK / P75=%.1fK / 均薪=%.1fK (n=%d)\n",
                    kpi.getSalaryP25K() != null ? kpi.getSalaryP25K() : 0.0,
                    kpi.getSalaryMedianK(),
                    kpi.getSalaryP75K() != null ? kpi.getSalaryP75K() : 0.0,
                    kpi.getSalaryAvgK() != null ? kpi.getSalaryAvgK() : 0.0,
                    kpi.getSalaryValidCount()));
        } else {
            sb.append("- 挂牌月薪分位：暂无可解析薪资\n");
        }
        if (insight.getPlatformBreakdown() != null && insight.getPlatformBreakdown().size() > 1) {
            sb.append("- 各平台构成：");
            sb.append(insight.getPlatformBreakdown().stream()
                    .map(p -> p.getPlatformLabel() + " " + p.getUniqueJobCount() + "岗"
                            + (p.getSalaryMedianK() != null ? "(中位" + p.getSalaryMedianK() + "K)" : ""))
                    .collect(Collectors.joining("；")));
            sb.append('\n');
        }
        if (insight.getTopSkills() != null && !insight.getTopSkills().isEmpty()) {
            sb.append("- 高频技能 TOP12：");
            sb.append(insight.getTopSkills().stream().limit(12)
                    .map(s -> outboundText(s.getSkill()) + "(" + s.getCoveragePct() + "%/"
                            + (s.getAvgSalaryMedianK() != null ? "均" + s.getAvgSalaryMedianK() + "K/" : "")
                            + s.getUserSkillStatus() + ")")
                    .collect(Collectors.joining("、")));
            sb.append('\n');
        }
        if (insight.getDistrictStats() != null && !insight.getDistrictStats().isEmpty()) {
            sb.append("- 热门商圈/区域 TOP5：");
            sb.append(insight.getDistrictStats().stream().limit(5)
                    .map(d -> outboundText(d.getDistrict()) + "(" + d.getJobCount() + "岗"
                            + (d.getAvgSalaryMedianK() != null ? "/均" + d.getAvgSalaryMedianK() + "K" : "") + ")")
                    .collect(Collectors.joining("、")));
            sb.append('\n');
        }

        sb.append("\n【三、求职者脱敏目标画像】\n");
        if (profile != null) {
            if (profile.getTargetRoles() != null && !profile.getTargetRoles().isEmpty()) {
                sb.append("- 目标岗位：").append(joinOutboundTerms(profile.getTargetRoles())).append('\n');
            }
            if (profile.getHomeCity() != null && !profile.getHomeCity().isBlank()) {
                sb.append("- 目标城市：").append(outboundText(profile.getHomeCity())).append('\n');
            }
            if (profile.getExpectedSalaryMinK() != null || profile.getExpectedSalaryMaxK() != null) {
                sb.append("- 期望月薪：")
                        .append(profile.getExpectedSalaryMinK() != null ? profile.getExpectedSalaryMinK() : "?")
                        .append("~")
                        .append(profile.getExpectedSalaryMaxK() != null ? profile.getExpectedSalaryMaxK() : "?")
                        .append("K\n");
            }
            if (profile.getCoreSkills() != null && !profile.getCoreSkills().isEmpty()) {
                sb.append("- 已具备核心技能：").append(joinOutboundTerms(profile.getCoreSkills())).append('\n');
            }
            if (profile.getBonusSkills() != null && !profile.getBonusSkills().isEmpty()) {
                sb.append("- 加分技能：").append(joinOutboundTerms(profile.getBonusSkills())).append('\n');
            }
            if (profile.getUserDegree() != null && !profile.getUserDegree().isBlank()) {
                sb.append("- 学历：").append(outboundText(profile.getUserDegree())).append('\n');
            }
            if (profile.getPresetMode() != null && !profile.getPresetMode().isBlank()) {
                sb.append("- 求职策略模式：").append(outboundText(profile.getPresetMode())).append('\n');
            }
        } else {
            sb.append("- 未填写详细画像，请给出面向该方向求职者的通用建议。\n");
        }

        sb.append("\n【四、代表性岗位 JD 样本（已脱敏，共 ").append(jdJobs.size()).append(" 份）】\n");
        int idx = 1;
        for (BossJobDataEntity job : jdJobs) {
            String snippet = truncate(outboundText(job.getJobDescription()).replaceAll("\\s+", " "), MAX_JD_SNIPPET_CHARS);
            sb.append(idx++).append(". ")
                    .append(outboundText(job.getJobName()))
                    .append(" | 薪资:").append(nonBlankOr(outboundText(job.getSalary()), "面议"))
                    .append(" | 经验:").append(nonBlankOr(outboundText(job.getExperience()), "不限"))
                    .append(" | 学历:").append(nonBlankOr(outboundText(job.getDegree()), "不限"))
                    .append(" | 行业:").append(nonBlankOr(outboundText(job.getIndustry()), "未标注"))
                    .append("\n   JD摘要: ").append(snippet).append('\n');
        }
        return sb.toString();
    }

    private static String joinOutboundTerms(List<String> values) {
        return values.stream().map(MarketSampleSummaryService::outboundText).collect(Collectors.joining("、"));
    }

    private static String outboundText(String value) {
        return ResumeSanitizer.sanitizeForExternalAi(safe(value));
    }

    private static List<String> cleanBulletList(JSONArray arr, int maxItems, int maxChars) {
        if (arr == null || arr.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        for (int i = 0; i < arr.length() && out.size() < maxItems; i++) {
            if (!(arr.opt(i) instanceof String text)) continue;
            String item = cleanText(text, maxChars);
            if (!item.isBlank()) {
                out.add(item);
            }
        }
        return out;
    }

    private static String cleanText(String raw, int maxChars) {
        if (raw == null) return "";
        String sanitized = ResumeSanitizer.sanitizeForExternalAi(raw).replaceAll("\\s+", " ").trim();
        return truncate(sanitized, maxChars);
    }

    private static String truncate(String s, int maxChars) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= maxChars ? t : t.substring(0, maxChars) + "…";
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String nonBlankOr(String s, String fallback) {
        return s != null && !s.isBlank() ? s.trim() : fallback;
    }
}
