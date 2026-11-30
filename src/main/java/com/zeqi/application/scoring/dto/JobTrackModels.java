package com.zeqi.application.scoring.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 「求职岗位（Job Track）」多方向调度与配套简历路由 DTO 集合。
 */
public final class JobTrackModels {

    private JobTrackModels() {}

    public static final long DEFAULT_TRACK_ID = 1L;
    public static final List<String> VALID_COLORS = List.of("celadon", "indigo", "amber", "plum", "slate");
    public static final List<String> ALL_PLATFORMS = List.of(
            ScoringModels.PLATFORM_BOSS,
            ScoringModels.PLATFORM_LIEPIN,
            ScoringModels.PLATFORM_JOB51,
            ScoringModels.PLATFORM_ZHILIAN
    );

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class JobTrackDto {
        private Long id;
        private String name;
        private String colorTag;
        private boolean enabled;
        @Getter(onMethod_ = @JsonProperty("isDefault"))
        @Setter(onMethod_ = @JsonProperty("isDefault"))
        private boolean isDefault;
        private int priority;
        private int quotaWeight;
        private Long resumeId;
        private String resumeTitle;
        private boolean resumeHasImage;
        private Long profileId;
        @Builder.Default
        private List<String> platforms = new ArrayList<>();
        @Builder.Default
        private List<String> searchKeywords = new ArrayList<>();
        private String sayHiOverride;
        private boolean autoGreet;
        private LocalDateTime lastRunAt;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;

        // 轻量聚合计数（供前端岗位胶囊与总览卡直观展示）
        private long matchedJobCount;
        private long sGradeCount;
        private long aGradeCount;
        private Integer expectedSalaryMinK;
        private Integer expectedSalaryMaxK;
        private String homeCity;
        private String presetMode;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CreateJobTrackRequest {
        private String name;
        private String colorTag;
        private Boolean enabled;
        private Integer priority;
        private Integer quotaWeight;
        private Long resumeId;
        private List<String> platforms;
        private List<String> searchKeywords;
        private String sayHiOverride;
        private Boolean autoGreet;
        /** 是否自动继承个人共享基线（学历、常驻城市、通勤偏好、全局排雷红线），默认 true */
        @Builder.Default
        private boolean inheritBaseline = true;
        /** 可选：从已有求职岗位完整克隆偏好与权重 */
        private Long cloneFromTrackId;
        /** 可选：套用所选母版简历已识别的技能词、期望职级与薪资 */
        @Builder.Default
        private boolean applyResumeDraft = true;
        /** 可选：行业或人群快捷冷启动模板（FRESH_GRAD / PRODUCT_OPS / TECH_AI / DESIGN_MEDIA / MARKETING_SALES / FINANCE_HR / GENERAL） */
        private String industryPreset;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpdateJobTrackRequest {
        private String name;
        private String colorTag;
        private Boolean enabled;
        private Integer priority;
        private Integer quotaWeight;
        /** 显式传入 resumeId；clearResume=true 时清空绑定 */
        private Long resumeId;
        private Boolean clearResume;
        private List<String> platforms;
        private List<String> searchKeywords;
        private String sayHiOverride;
        private Boolean autoGreet;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SaveTrackProfileRequest {
        private ScoringModels.PreferenceProfileDto profile;
        /** 是否同时将本次修改的个人基线字段（学历/常驻城市/通勤偏好/全局排雷红线）同步到其他全部求职岗位 */
        private boolean syncBaselineToAllTracks;
    }

    /**
     * 个人共享基线统一更新请求（一次更新同步至全部求职岗位，绝不覆盖各岗位的方向、技能、薪资与星级权重）。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpdatePersonalBaselineRequest {
        private String userDegree;
        private String homeCity;
        private List<String> preferredDistricts;
        private String remotePreference;
        private ScoringModels.HardVetoRules hardVetoRules;
        private Integer unseenWarnDays;
        private Integer unseenDemoteDays;
        /** 是否同步更新全部求职岗位的默认城市（默认 true；若为 false 仅更新学历/通用红线/沉降天数） */
        @Builder.Default
        private boolean applyCityToAllTracks = true;
    }

    /**
     * 同一岗位在多个求职轨道下的独立评分摘要（供「全部岗位」徽章与抽屉多轨切换条展示）。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TrackScoreSummaryDto {
        private Long trackId;
        private String trackName;
        private String colorTag;
        private Double preScore;
        private String preGrade;
        private boolean vetoTriggered;
        private Double aiScore;
        private String aiGrade;
        private boolean matchedByCollection;
    }

    /**
     * 去程序员偏置的跨行业 / 人群快捷冷启动预设定义。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class IndustryTrackPresetDto {
        private String code;
        private String name;
        private String description;
        private String crowdTag;
        private String scoringPresetMode;
        @Builder.Default
        private List<String> suggestedRoles = new ArrayList<>();
        @Builder.Default
        private List<String> coreSkills = new ArrayList<>();
        @Builder.Default
        private List<String> bonusSkills = new ArrayList<>();
        @Builder.Default
        private List<String> excludeKeywords = new ArrayList<>();
        @Builder.Default
        private List<String> targetLevels = new ArrayList<>();
    }

    public static List<IndustryTrackPresetDto> defaultIndustryPresets() {
        return List.of(
                IndustryTrackPresetDto.builder()
                        .code("FRESH_GRAD")
                        .name("应届生 / 校招实习")
                        .description("放宽工作年限门槛、重点盯防培训贷/招转培/劳务派遣陷阱，优先关注团队成长与薪资真实性")
                        .crowdTag("校招 · 实习")
                        .scoringPresetMode("FRESH_GRAD")
                        .suggestedRoles(List.of("管培生", "运营专员", "产品助理", "研发工程师"))
                        .coreSkills(List.of("沟通协作", "数据分析", "Office/Excel", "项目推进"))
                        .bonusSkills(List.of("实习经历", "SQL", "AI工具提效", "英语六级"))
                        .excludeKeywords(List.of("培训贷", "付费培训", "招转培", "劳务派遣", "电话销售", "外包", "驻场"))
                        .targetLevels(List.of("JUNIOR"))
                        .build(),
                IndustryTrackPresetDto.builder()
                        .code("PRODUCT_OPS")
                        .name("产品 / 运营 / 电商")
                        .description("覆盖互联网产品经理、用户/活动/内容/电商运营及新媒体增长岗位")
                        .crowdTag("产品 · 运营")
                        .scoringPresetMode("BALANCED")
                        .suggestedRoles(List.of("电商运营", "产品经理", "用户运营", "内容运营"))
                        .coreSkills(List.of("用户增长", "活动策划", "数据分析", "转化漏斗", "内容运营", "私域运营"))
                        .bonusSkills(List.of("直播投流", "千川/巨量", "AI产品", "SQL", "A/B测试", "跨部门推进"))
                        .excludeKeywords(List.of("纯电销", "地推", "刷单", "外包", "劳务派遣"))
                        .targetLevels(List.of("MID", "SENIOR"))
                        .build(),
                IndustryTrackPresetDto.builder()
                        .code("TECH_AI")
                        .name("技术研发 / AI 应用")
                        .description("覆盖后端、前端、全栈、测试、运维、数据开发及大模型应用/Agent 工程方向")
                        .crowdTag("研发 · AI")
                        .scoringPresetMode("BALANCED")
                        .suggestedRoles(List.of("AI应用开发", "Java后端", "全栈开发", "前端工程师"))
                        .coreSkills(List.of("Java", "Python", "TypeScript", "Spring Boot", "React", "MySQL", "Redis"))
                        .bonusSkills(List.of("LLM", "Agent", "RAG", "Docker", "Kubernetes", "高并发"))
                        .excludeKeywords(List.of("外包", "驻场", "人力外派", "劳务派遣"))
                        .targetLevels(List.of("MID", "SENIOR"))
                        .build(),
                IndustryTrackPresetDto.builder()
                        .code("DESIGN_MEDIA")
                        .name("设计 / 视觉 / 传媒")
                        .description("覆盖 UI/UX 交互、品牌平面、电商视觉、视频剪辑及新媒体编导方向")
                        .crowdTag("设计 · 传媒")
                        .scoringPresetMode("GROWTH")
                        .suggestedRoles(List.of("UI设计师", "平面设计", "视觉设计", "视频剪辑"))
                        .coreSkills(List.of("Figma", "Photoshop", "Illustrator", "视觉设计", "交互设计", "品牌设计"))
                        .bonusSkills(List.of("C4D", "After Effects", "AIGC绘图", "剪映/PR", "动效设计"))
                        .excludeKeywords(List.of("外包", "无偿试稿", "驻场", "劳务派遣"))
                        .targetLevels(List.of("MID", "SENIOR"))
                        .build(),
                IndustryTrackPresetDto.builder()
                        .code("MARKETING_SALES")
                        .name("市场 / 品牌 / B端销售")
                        .description("覆盖品牌公关、市场投放、渠道商务、大客户销售及解决方案顾问")
                        .crowdTag("市场 · 商务")
                        .scoringPresetMode("HIGH_PAY")
                        .suggestedRoles(List.of("市场经理", "商务拓展", "大客户销售", "渠道经理"))
                        .coreSkills(List.of("市场推广", "商务谈判", "渠道拓展", "大客户维护", "方案策划"))
                        .bonusSkills(List.of("SaaS销售", "品牌投放", "行业峰会", "CRM管理", "招投标"))
                        .excludeKeywords(List.of("纯电销", "保险代理", "网销话术", "外包"))
                        .targetLevels(List.of("MID", "SENIOR"))
                        .build(),
                IndustryTrackPresetDto.builder()
                        .code("FINANCE_HR")
                        .name("财务 / 金融 / 人力行政")
                        .description("覆盖会计审计、财务分析、风控合规、HRBP、招聘及综合行政方向")
                        .crowdTag("职能 · 金融")
                        .scoringPresetMode("STABLE")
                        .suggestedRoles(List.of("财务分析", "总账会计", "HRBP", "招聘专员", "行政主管"))
                        .coreSkills(List.of("财务核算", "预算分析", "税务筹划", "招聘配置", "绩效薪酬", "员工关系"))
                        .bonusSkills(List.of("CPA", "中级会计", "SAP/用友/金蝶", "劳动法合规", "Excel函数"))
                        .excludeKeywords(List.of("外包", "劳务派遣", "代理记账销售", "电话邀约"))
                        .targetLevels(List.of("MID", "SENIOR"))
                        .build(),
                IndustryTrackPresetDto.builder()
                        .code("GENERAL")
                        .name("通用综合 / 自由定制")
                        .description("不预置行业偏置，按个人简历与目标方向自由填写关键词、技能与排雷红线")
                        .crowdTag("全行业")
                        .scoringPresetMode("BALANCED")
                        .suggestedRoles(List.of())
                        .coreSkills(List.of())
                        .bonusSkills(List.of())
                        .excludeKeywords(List.of("外包", "劳务派遣"))
                        .targetLevels(List.of("MID"))
                        .build()
        );
    }
}
