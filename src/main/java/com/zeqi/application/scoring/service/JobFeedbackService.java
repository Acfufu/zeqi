package com.zeqi.application.scoring.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.entity.JobFeedbackEntity;
import com.zeqi.application.scoring.mapper.JobFeedbackMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformJobAdapter;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.service.BossService;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

/**
 * M3（Issue #5）：忽略/拉黑原因回流与轻量可解释调优建议服务（0-Key、纯本地 SQL 聚合，绝不做黑盒自动改权重）。
 */
@Slf4j
@Service
public class JobFeedbackService {

    public static final String ACTION_IGNORE = "IGNORE";
    public static final String ACTION_BLACKLIST_COMPANY = "BLACKLIST_COMPANY";

    public static final String REASON_SALARY_LOW = "SALARY_LOW";
    public static final String REASON_ROLE_MISMATCH = "ROLE_MISMATCH";
    public static final String REASON_LOCATION_BAD = "LOCATION_BAD";
    public static final String REASON_COMPANY_RISK = "COMPANY_RISK";
    public static final String REASON_THRESHOLD_MISMATCH = "THRESHOLD_MISMATCH";
    public static final String REASON_OTHER = "OTHER";

    public static final String SUGGEST_RAISE_HARD_FLOOR = "RAISE_HARD_FLOOR";
    public static final String SUGGEST_ADD_EXCLUDE_KEYWORD = "ADD_EXCLUDE_KEYWORD";
    public static final String SUGGEST_ENABLE_OUTSOURCE_VETO = "ENABLE_OUTSOURCE_VETO";
    public static final String SUGGEST_INFO = "INFO";

    private static final Map<String, String> REASON_LABELS = new LinkedHashMap<>();
    static {
        REASON_LABELS.put(REASON_SALARY_LOW, "薪资偏低 / 福利不及预期");
        REASON_LABELS.put(REASON_ROLE_MISMATCH, "岗位方向或技能不符");
        REASON_LABELS.put(REASON_LOCATION_BAD, "城市或通勤不合适");
        REASON_LABELS.put(REASON_COMPANY_RISK, "公司性质 / 外包 / 避坑");
        REASON_LABELS.put(REASON_THRESHOLD_MISMATCH, "学历或经验门槛不符");
        REASON_LABELS.put(REASON_OTHER, "其他原因");
    }

    private final JobFeedbackMapper feedbackMapper;
    private final PlatformJobAdapterRegistry adapterRegistry;
    private final PreferenceProfileService preferenceProfileService;
    private final JobTrackService jobTrackService;

    @Autowired
    public JobFeedbackService(
            @Autowired(required = false) JobFeedbackMapper feedbackMapper,
            @Autowired(required = false) PlatformJobAdapterRegistry adapterRegistry,
            @Autowired(required = false) PreferenceProfileService preferenceProfileService,
            @Autowired(required = false) JobTrackService jobTrackService
    ) {
        this.feedbackMapper = feedbackMapper;
        this.adapterRegistry = adapterRegistry;
        this.preferenceProfileService = preferenceProfileService;
        this.jobTrackService = jobTrackService;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FeedbackRecordRequest {
        private String platform;
        private Long jobId;
        private String jobKey;
        private Long trackId;
        private String actionType;
        private String reasonCode;
        private String reasonNote;
        private String companyName;
        private String jobName;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReasonStatDto {
        private String code;
        private String label;
        private int count;
        private double share;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NameCountDto {
        private String name;
        private int count;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TuningSuggestionDto {
        private String id;
        private String title;
        private String detail;
        private String actionType;
        private String suggestedValue;
        private String actionLabel;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FeedbackInsightsDto {
        private int days;
        private Long trackId;
        private int totalCount;
        private int ignoreCount;
        private int blacklistCount;
        private List<ReasonStatDto> reasonDistribution;
        private List<NameCountDto> topIndustries;
        private List<NameCountDto> topScales;
        private List<NameCountDto> salaryBands;
        private List<TuningSuggestionDto> suggestions;
    }

    public static String normalizeReasonCode(String raw) {
        if (raw == null || raw.isBlank()) return REASON_OTHER;
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return REASON_LABELS.containsKey(up) ? up : REASON_OTHER;
    }

    public static String reasonLabel(String code) {
        return REASON_LABELS.getOrDefault(normalizeReasonCode(code), "其他原因");
    }

    public static String normalizeActionType(String raw) {
        if (raw != null && ACTION_BLACKLIST_COMPANY.equalsIgnoreCase(raw.trim())) {
            return ACTION_BLACKLIST_COMPANY;
        }
        return ACTION_IGNORE;
    }

    public JobFeedbackEntity recordFeedback(FeedbackRecordRequest req) {
        if (feedbackMapper == null || req == null) return null;
        String platform = safeNormalizePlatform(req.getPlatform());
        String actionType = normalizeActionType(req.getActionType());
        String reasonCode = normalizeReasonCode(req.getReasonCode());
        String reasonNote = clampNullable(req.getReasonNote(), 300);

        CanonicalJob job = resolveCanonicalJob(platform, req.getJobId(), req.getJobKey());
        String jobKey = job != null && isNonBlank(job.getJobKey())
                ? job.getJobKey().trim()
                : (isNonBlank(req.getJobKey()) ? req.getJobKey().trim()
                : (req.getJobId() != null ? platform + ":id:" + req.getJobId()
                : (isNonBlank(req.getCompanyName()) ? "company:" + req.getCompanyName().trim() : "unknown")));

        String companyName = job != null && isNonBlank(job.getCompanyName())
                ? job.getCompanyName().trim() : clampNullable(req.getCompanyName(), 120);
        String jobName = job != null && isNonBlank(job.getJobName())
                ? job.getJobName().trim() : clampNullable(req.getJobName(), 120);
        String industry = job != null ? clampNullable(job.getIndustry(), 80) : null;
        String scale = job != null ? clampNullable(job.getCompanyScale(), 60) : null;
        Double salaryMedianK = resolveSalaryMedianK(job != null ? job.getSalary() : null);

        Long trackId = req.getTrackId() != null && req.getTrackId() > 0 ? req.getTrackId() : null;
        LocalDateTime now = LocalDateTime.now();
        ScoringWriteLock.LOCK.lock();
        try {
            // 10 分钟内对同一岗位同一动作补选/改选原因时直接就地更新，避免重复计数
            List<JobFeedbackEntity> recent = feedbackMapper.selectList(
                    new QueryWrapper<JobFeedbackEntity>()
                            .eq("platform", platform)
                            .eq("job_key", jobKey)
                            .eq("action_type", actionType)
                            .eq(trackId != null, "track_id", trackId)
                            .isNull(trackId == null, "track_id")
                            .ge("created_at", now.minusMinutes(10))
                            .orderByDesc("id"));
            if (recent != null && !recent.isEmpty()) {
                JobFeedbackEntity existing = recent.getFirst();
                existing.setReasonCode(reasonCode);
                if (reasonNote != null) existing.setReasonNote(reasonNote);
                if (companyName != null && !isNonBlank(existing.getCompanyName())) existing.setCompanyName(companyName);
                if (jobName != null && !isNonBlank(existing.getJobName())) existing.setJobName(jobName);
                if (industry != null && !isNonBlank(existing.getIndustry())) existing.setIndustry(industry);
                if (scale != null && !isNonBlank(existing.getCompanyScale())) existing.setCompanyScale(scale);
                if (salaryMedianK != null && existing.getSalaryMedianK() == null) existing.setSalaryMedianK(salaryMedianK);
                feedbackMapper.updateById(existing);
                return existing;
            }

            JobFeedbackEntity entity = new JobFeedbackEntity();
            entity.setPlatform(platform);
            entity.setJobKey(jobKey);
            entity.setSourceRowId(req.getJobId());
            entity.setTrackId(trackId);
            entity.setActionType(actionType);
            entity.setReasonCode(reasonCode);
            entity.setReasonNote(reasonNote);
            entity.setCompanyName(companyName);
            entity.setJobName(jobName);
            entity.setIndustry(industry);
            entity.setCompanyScale(scale);
            entity.setSalaryMedianK(salaryMedianK);
            entity.setCreatedAt(now);
            feedbackMapper.insert(entity);
            return entity;
        } finally {
            ScoringWriteLock.LOCK.unlock();
        }
    }

    public FeedbackInsightsDto getInsights(int rawDays, Long trackId) {
        int days = Math.max(7, Math.min(180, rawDays <= 0 ? 30 : rawDays));
        if (feedbackMapper == null) {
            return emptyInsights(days, trackId);
        }
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        QueryWrapper<JobFeedbackEntity> qw = new QueryWrapper<JobFeedbackEntity>()
                .ge("created_at", since)
                .orderByDesc("created_at");
        if (trackId != null && trackId > 0) {
            qw.and(w -> w.eq("track_id", trackId).or().isNull("track_id"));
        }
        List<JobFeedbackEntity> rows = feedbackMapper.selectList(qw);
        if (rows == null || rows.isEmpty()) {
            return emptyInsights(days, trackId);
        }

        int total = rows.size();
        int ignoreCount = 0;
        int blacklistCount = 0;
        Map<String, Integer> reasonCounts = new LinkedHashMap<>();
        for (String code : REASON_LABELS.keySet()) {
            reasonCounts.put(code, 0);
        }
        Map<String, Integer> industryCounts = new HashMap<>();
        Map<String, Integer> riskIndustryCounts = new HashMap<>();
        Map<String, Integer> scaleCounts = new HashMap<>();
        Map<String, Integer> salaryBandCounts = new LinkedHashMap<>();
        salaryBandCounts.put("≤10K", 0);
        salaryBandCounts.put("10-15K", 0);
        salaryBandCounts.put("15-20K", 0);
        salaryBandCounts.put("20-30K", 0);
        salaryBandCounts.put(">30K", 0);

        List<Double> salaryLowSamples = new ArrayList<>();
        for (JobFeedbackEntity row : rows) {
            if (ACTION_BLACKLIST_COMPANY.equalsIgnoreCase(row.getActionType())) blacklistCount++;
            else ignoreCount++;

            String rc = normalizeReasonCode(row.getReasonCode());
            reasonCounts.merge(rc, 1, Integer::sum);

            if (isNonBlank(row.getIndustry())) {
                String ind = row.getIndustry().trim();
                industryCounts.merge(ind, 1, Integer::sum);
                if (REASON_COMPANY_RISK.equals(rc) || ACTION_BLACKLIST_COMPANY.equalsIgnoreCase(row.getActionType())) {
                    riskIndustryCounts.merge(ind, 1, Integer::sum);
                }
            }
            if (isNonBlank(row.getCompanyScale())) {
                scaleCounts.merge(row.getCompanyScale().trim(), 1, Integer::sum);
            }
            if (row.getSalaryMedianK() != null && row.getSalaryMedianK() > 0) {
                double sal = row.getSalaryMedianK();
                String band = sal <= 10.0 ? "≤10K"
                        : sal <= 15.0 ? "10-15K"
                        : sal <= 20.0 ? "15-20K"
                        : sal <= 30.0 ? "20-30K"
                        : ">30K";
                salaryBandCounts.merge(band, 1, Integer::sum);
                if (REASON_SALARY_LOW.equals(rc)) {
                    salaryLowSamples.add(sal);
                }
            }
        }

        List<ReasonStatDto> reasonStats = reasonCounts.entrySet().stream()
                .filter(e -> e.getValue() > 0)
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .map(e -> ReasonStatDto.builder()
                        .code(e.getKey())
                        .label(reasonLabel(e.getKey()))
                        .count(e.getValue())
                        .share(Math.round((e.getValue() * 1000.0) / total) / 1000.0)
                        .build())
                .toList();

        List<NameCountDto> topIndustries = topN(industryCounts, 5);
        List<NameCountDto> topScales = topN(scaleCounts, 5);
        List<NameCountDto> salaryBands = salaryBandCounts.entrySet().stream()
                .filter(e -> e.getValue() > 0)
                .map(e -> new NameCountDto(e.getKey(), e.getValue()))
                .toList();

        PreferenceProfileDto profile = loadProfile(trackId);
        List<TuningSuggestionDto> suggestions = buildDeterministicSuggestions(
                days, reasonCounts, salaryLowSamples, riskIndustryCounts, industryCounts, profile);

        return FeedbackInsightsDto.builder()
                .days(days)
                .trackId(trackId)
                .totalCount(total)
                .ignoreCount(ignoreCount)
                .blacklistCount(blacklistCount)
                .reasonDistribution(reasonStats)
                .topIndustries(topIndustries)
                .topScales(topScales)
                .salaryBands(salaryBands)
                .suggestions(suggestions)
                .build();
    }

    private List<TuningSuggestionDto> buildDeterministicSuggestions(
            int days,
            Map<String, Integer> reasonCounts,
            List<Double> salaryLowSamples,
            Map<String, Integer> riskIndustryCounts,
            Map<String, Integer> industryCounts,
            PreferenceProfileDto profile
    ) {
        List<TuningSuggestionDto> out = new ArrayList<>();
        Integer currentFloor = profile != null ? profile.getHardFloorSalaryK() : null;
        Set<String> existingExcludes = new HashSet<>();
        if (profile != null && profile.getExcludeKeywords() != null) {
            for (String kw : profile.getExcludeKeywords()) {
                if (isNonBlank(kw)) existingExcludes.add(kw.trim().toLowerCase(Locale.ROOT));
            }
        }
        boolean outsourceVetoOn = profile != null && profile.getHardVetoRules() != null
                && profile.getHardVetoRules().isVetoOutsource();

        // 建议 1：因薪资偏低多次忽略 -> 建议提高硬底薪
        int salaryLowCount = reasonCounts.getOrDefault(REASON_SALARY_LOW, 0);
        if (salaryLowCount >= 3 && !salaryLowSamples.isEmpty()) {
            Collections.sort(salaryLowSamples);
            int p75Idx = Math.min(salaryLowSamples.size() - 1, (int) Math.floor(salaryLowSamples.size() * 0.75));
            int rejectedCapK = Math.max(1, (int) Math.round(salaryLowSamples.get(p75Idx)));
            int suggestedFloor = Math.min(200, rejectedCapK + 1);
            if (currentFloor == null || suggestedFloor > currentFloor) {
                out.add(TuningSuggestionDto.builder()
                        .id("raise-hard-floor-" + suggestedFloor)
                        .title("提高最低可接受底薪至 " + suggestedFloor + "K")
                        .detail(String.format("近 %d 天因「薪资偏低」忽略 %d 个岗位（多数 ≤ %dK），调高硬底薪可直接在初筛过滤低薪岗。",
                                days, salaryLowCount, rejectedCapK))
                        .actionType(SUGGEST_RAISE_HARD_FLOOR)
                        .suggestedValue(String.valueOf(suggestedFloor))
                        .actionLabel("一键调至 " + suggestedFloor + "K")
                        .build());
            }
        }

        // 建议 2：多次因公司避坑忽略/拉黑 -> 开启外包红线或加入行业排除词
        int companyRiskCount = reasonCounts.getOrDefault(REASON_COMPANY_RISK, 0);
        if (companyRiskCount >= 2 && !outsourceVetoOn && out.size() < 3) {
            out.add(TuningSuggestionDto.builder()
                    .id("enable-outsource-veto")
                    .title("开启「外包 / 驻场一票否决」红线")
                    .detail(String.format("近 %d 天因「公司性质 / 外包 / 避坑」拒绝了 %d 个岗位，开启外包红线后系统会自动将外包/驻场降档沉底。",
                            days, companyRiskCount))
                    .actionType(SUGGEST_ENABLE_OUTSOURCE_VETO)
                    .suggestedValue("true")
                    .actionLabel("一键开启外包红线")
                    .build());
        }

        // 建议 3：高频常拒行业 -> 一键加入排除关键词
        List<NameCountDto> riskTop = topN(riskIndustryCounts.isEmpty() ? industryCounts : riskIndustryCounts, 3);
        for (NameCountDto ind : riskTop) {
            if (out.size() >= 3) break;
            if (ind.getCount() < 2) continue;
            String kw = ind.getName().trim();
            if (kw.length() < 2 || kw.length() > 16) continue;
            if (existingExcludes.contains(kw.toLowerCase(Locale.ROOT))) continue;
            out.add(TuningSuggestionDto.builder()
                    .id("exclude-industry-" + kw)
                    .title("将「" + kw + "」加入排除关键词")
                    .detail(String.format("近 %d 天已拒绝 %d 个「%s」相关岗位，加入排除词后初筛将自动扣分避坑。",
                            days, ind.getCount(), kw))
                    .actionType(SUGGEST_ADD_EXCLUDE_KEYWORD)
                    .suggestedValue(kw)
                    .actionLabel("一键加入排除词")
                    .build());
        }

        // 建议 4（兜底提示）：通勤/地点高频不符
        int locBadCount = reasonCounts.getOrDefault(REASON_LOCATION_BAD, 0);
        if (locBadCount >= 3 && out.size() < 3) {
            out.add(TuningSuggestionDto.builder()
                    .id("review-districts")
                    .title("建议收紧目标城市或意向商圈")
                    .detail(String.format("近 %d 天因「城市或通勤不合适」忽略了 %d 个岗位，可在上方补充精准意向商圈或调高「通勤与地点」权重。",
                            days, locBadCount))
                    .actionType(SUGGEST_INFO)
                    .suggestedValue("")
                    .actionLabel("前往上方调整")
                    .build());
        }

        return out.size() > 3 ? out.subList(0, 3) : out;
    }

    private PreferenceProfileDto loadProfile(Long trackId) {
        try {
            if (trackId != null && trackId > 0 && jobTrackService != null) {
                return jobTrackService.getProfileForTrack(trackId);
            }
            if (preferenceProfileService != null) {
                return preferenceProfileService.getOrCreateActiveProfile();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private CanonicalJob resolveCanonicalJob(String platform, Long jobId, String jobKey) {
        if (adapterRegistry == null) return null;
        PlatformJobAdapter adapter = adapterRegistry.find(platform).orElse(null);
        if (adapter == null) return null;
        try {
            if (jobId != null && jobId > 0) {
                CanonicalJob byId = adapter.getJobById(jobId);
                if (byId != null) return byId;
            }
            if (isNonBlank(jobKey)) {
                return adapter.getJobByKey(jobKey.trim());
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static Double resolveSalaryMedianK(String salaryText) {
        if (!isNonBlank(salaryText)) return null;
        BossService.MonthlySalaryRange range = BossService.parseMonthlySalaryRange(salaryText);
        if (range == null) return null;
        double mid = (range.minK() + range.maxK()) / 2.0;
        return mid > 0 ? Math.round(mid * 10.0) / 10.0 : null;
    }

    private static List<NameCountDto> topN(Map<String, Integer> map, int limit) {
        return map.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(limit)
                .map(e -> new NameCountDto(e.getKey(), e.getValue()))
                .toList();
    }

    private static FeedbackInsightsDto emptyInsights(int days, Long trackId) {
        return FeedbackInsightsDto.builder()
                .days(days)
                .trackId(trackId)
                .totalCount(0)
                .ignoreCount(0)
                .blacklistCount(0)
                .reasonDistribution(List.of())
                .topIndustries(List.of())
                .topScales(List.of())
                .salaryBands(List.of())
                .suggestions(List.of())
                .build();
    }

    private static String safeNormalizePlatform(String raw) {
        if (raw == null || raw.isBlank()) return ScoringModels.PLATFORM_BOSS;
        try {
            return ScoringModels.normalizePlatform(raw);
        } catch (Exception e) {
            return ScoringModels.PLATFORM_BOSS;
        }
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String clampNullable(String s, int maxLen) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        return t.length() <= maxLen ? t : t.substring(0, maxLen);
    }
}
