package com.zeqi.application.scoring.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * Phase 2：市场与行业现状分析大盘 DTO 模型。
 * 所有统计均附带明确样本口径、去重键说明、时间窗与有效样本分母，避免口径混淆与以偏概全。
 */
public final class MarketInsightModels {

    private MarketInsightModels() {}

    public static final String TIER_JUNIOR = "JUNIOR";
    public static final String TIER_MID = "MID";
    public static final String TIER_SENIOR = "SENIOR";
    public static final String TIER_STAFF_EXPERT = "STAFF_EXPERT";
    public static final String TIER_MANAGEMENT = "MANAGEMENT";
    public static final String TIER_UNSPECIFIED = "UNSPECIFIED";

    public static final List<String> SENIORITY_ORDER = List.of(
            TIER_JUNIOR,
            TIER_MID,
            TIER_SENIOR,
            TIER_STAFF_EXPERT,
            TIER_MANAGEMENT,
            TIER_UNSPECIFIED
    );

    public static final Map<String, String> SENIORITY_LABELS = Map.of(
            TIER_JUNIOR, "基层 / 初级",
            TIER_MID, "中层 / 骨干",
            TIER_SENIOR, "高级 / 资深",
            TIER_STAFF_EXPERT, "资深专家 / 架构",
            TIER_MANAGEMENT, "管理岗",
            TIER_UNSPECIFIED, "未明确职级"
    );

    public static final List<String> EXPERIENCE_ORDER = List.of(
            "经验不限",
            "在校/应届",
            "1年以内",
            "1-3年",
            "3-5年",
            "5-10年",
            "10年以上",
            "未标注"
    );

    public static final List<String> FINANCING_BUCKETS = List.of(
            "已上市",
            "成熟期(C/D轮+)",
            "成长期(A/B轮)",
            "早期/未融资",
            "不需要融资/未标注"
    );

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SampleConfidence {
        /** NONE | INSUFFICIENT | LOW | MODERATE | HIGH */
        private String level;
        private String label;
        private boolean lowSampleWarning;
        private int recommendedMinSamples;
        private int effectiveSampleCount;
        private String message;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PlatformBreakdownItem {
        private String platform;
        private String platformLabel;
        private int rawJobCount;
        private int uniqueJobCount;
        private int activeJobCount;
        private int salaryValidCount;
        private Double salaryP25K;
        private Double salaryMedianK;
        private Double salaryP75K;
        private Double salaryAvgK;
        private double sharePct;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SalaryHistogramBucket {
        private String label;
        private Double minK;
        private Double maxK;
        private int jobCount;
        private double sharePct;
        private boolean inExpectedRange;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AiMarketSummaryDto {
        private boolean success;
        private String message;
        private String marketTemperature;
        private List<String> implicitRequirements;
        private List<String> skillGapAdvice;
        private List<String> salaryNegotiationTips;
        private String sampleBasedDisclaimer;
        private String modelUsed;
        private String generatedAt;
        private int sampleCount;
        private int salaryValidCount;
        private int jdAnalyzedCount;
        private String confidenceLevel;
        private boolean aiConfigured;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SampleMeta {
        private String sourceLabel;
        private String dedupKeyRule;
        private int windowDays;
        private boolean includeInactive;
        private boolean includeFiltered;
        private int excludedFilteredCount;
        private String windowStart;
        private String windowEnd;
        private int rawMatchedRows;
        private int uniqueJobCount;
        private int activeJobCount;
        private int salaryValidCount;
        private int jdValidCount;
        private int observedValidCount;
        /** M2-A：跨平台聚合模式元数据与样本置信度评估 */
        private boolean crossPlatform;
        private List<String> includedPlatforms;
        private int crossPlatformMergedCount;
        private SampleConfidence confidence;
        /** T-18（P2）：样本来源口径与个性化推荐占比保护 */
        private String sourceFilter;
        private int keywordSearchSampleCount;
        private int expectFeedSampleCount;
        private int favoriteSampleCount;
        private double personalizedRatioPct;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OverviewKpi {
        private int uniqueJobs;
        private int activeJobs;
        private int deliveredJobs;
        private int pendingJobs;
        private int filteredJobs;
        private int failedJobs;
        private Double salaryP25K;
        private Double salaryMedianK;
        private Double salaryP75K;
        private Double salaryAvgK;
        private int salaryValidCount;
        private Integer expectedSalaryMinK;
        private Integer expectedSalaryMaxK;
        private int activeHrJobCount;
        private Double activeHrRatioPct;
        private int staleHrJobCount;
        private int highGradeJobCount;
        private Double highGradeRatioPct;
        private int longStandingCount;
        private Double longStandingRatioPct;
        private int observedValidCount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SeniorityBucket {
        private String tierCode;
        private String tierLabel;
        private int jobCount;
        private double sharePct;
        private int salaryValidCount;
        private Double p25K;
        private Double medianK;
        private Double p75K;
        private Double avgK;
        private Double minK;
        private Double maxK;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ExperienceBucket {
        private String experienceLabel;
        private int jobCount;
        private double sharePct;
        private int salaryValidCount;
        private Double p25K;
        private Double medianK;
        private Double p75K;
        private Double avgK;
        private Double minK;
        private Double maxK;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillFrequencyItem {
        private String skill;
        /** M2-A：跨行业技能大类编码（TECH_AI / PRODUCT_OPS / DESIGN_MEDIA / MARKETING_SALES / FINANCE_LEGAL / HR_ADMIN / ENGINEERING_SUPPLY / GENERAL / USER_CUSTOM） */
        private String category;
        private String categoryLabel;
        private int jobCount;
        private double coveragePct;
        private int salaryValidCount;
        private Double avgSalaryMedianK;
        /** CORE = 用户核心技能, BONUS = 用户加分技能, GAP = 市场高频但用户尚未填写 */
        private String userSkillStatus;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DistrictStatItem {
        private String district;
        private int jobCount;
        private int salaryValidCount;
        private Double avgSalaryMedianK;
        private Double medianSalaryK;
        private boolean preferred;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CompanyScaleStatItem {
        private String scale;
        private int jobCount;
        private int salaryValidCount;
        private Double avgSalaryMedianK;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class IndustryFinancingRow {
        private String industry;
        private int totalCount;
        private Map<String, Integer> stageCounts;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NameCount {
        private String name;
        private int count;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ActiveCompanyItem {
        private String companyName;
        private String industry;
        private String financingStage;
        private String companyScale;
        private int activeJobCount;
        private int salaryValidCount;
        private Double avgSalaryMedianK;
        private double activeHrRatioPct;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MapJobPoint {
        private Long id;
        /** M2-A：跨平台聚合模式下标记该点位所属主平台及跨平台覆盖列表 */
        private String platform;
        private String platformLabel;
        private List<String> sourcePlatforms;
        private String jobName;
        private String companyName;
        private String salary;
        private Double salaryMedianK;
        private String location;
        private String city;
        private String district;
        private String businessDistrict;
        private String buildingName;
        private String companyAddress;
        private Double longitude;
        private Double latitude;
        /** EXACT / DISTRICT_ESTIMATE / CITY_ESTIMATE / NONE */
        private String geoPrecision;
        /** BOSS_RAW / AMAP_GEOCODE / DISTRICT_FALLBACK / CITY_FALLBACK */
        private String geoSource;
        private String grade;
        private Double totalScore;
        private String hrActiveStatus;
        private boolean activeHr;
        private String deliveryStatus;
        private String industry;
        private String companyScale;
        private String financingStage;
        private String experience;
        private String degree;
        private String jobUrl;
        private boolean preferredDistrict;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GeoMapData {
        private boolean amapKeyConfigured;
        private int totalJobCount;
        private int exactCount;
        private int estimatedCount;
        private int unlocatedCount;
        private List<Long> backfillJobIds;
        private Map<String, List<Long>> backfillJobIdsByPlatform;
        private String homeCity;
        private Double centerLng;
        private Double centerLat;
        private List<MapJobPoint> points;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class VacancyLifecycleSummary {
        private List<NameCount> stageBreakdown;
        private int closedJobCount;
        private Double avgClosedVacancyDays;
        private int recentChangeCount;
        private List<NameCount> changeTypeCounts;
        private List<ScoringModels.JobChangeItemDto> recentChanges;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MarketInsightResponse {
        private SampleMeta meta;
        private OverviewKpi kpi;
        private List<SeniorityBucket> seniorityStats;
        private List<ExperienceBucket> experienceStats;
        private List<SkillFrequencyItem> topSkills;
        private List<String> topGapSkills;
        private List<DistrictStatItem> districtStats;
        private List<CompanyScaleStatItem> companyScaleStats;
        private List<String> financingStageOrder;
        private List<IndustryFinancingRow> industryFinancingMatrix;
        private List<NameCount> dailyDiscoveryTrend;
        private List<NameCount> observationDurationBuckets;
        private List<ActiveCompanyItem> topActiveCompanies;
        private List<NameCount> gradeBreakdown;
        private List<NameCount> deliveryStatusBreakdown;
        private List<NameCount> degreeBreakdown;
        private List<NameCount> salaryBuckets;
        /** M2-A：全行业精细化薪资分布直方图（带占比与期望区间命中高亮） */
        private List<SalaryHistogramBucket> salaryHistogram;
        /** M2-A：跨 4 平台聚合构成与薪资水位对比（单平台下同样返回 1 条摘要） */
        private List<PlatformBreakdownItem> platformBreakdown;
        /** M2-A：当前样本命中过的技能大类分布，供前端跨行业切换筛选 */
        private List<NameCount> skillCategoryBreakdown;
        private List<NameCount> companyScaleBreakdown;
        private GeoMapData geoMap;
        private VacancyLifecycleSummary vacancyLifecycle;
        private List<NameCount> sourceKeywordCounts;
        /** 是否已配置外部 AI（控制前端「AI 提炼样本趋势」按钮引导文案，未配置时 0-Key 照常可用） */
        private boolean aiSummaryAvailable;
    }
}
