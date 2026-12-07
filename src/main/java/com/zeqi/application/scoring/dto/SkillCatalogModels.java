package com.zeqi.application.scoring.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * T-20：跨行业技能词库透明化、用户管理、词包导入导出与 JD 新词发现模型集合。
 */
public final class SkillCatalogModels {

    private SkillCatalogModels() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillCategoryMetaDto {
        private String code;
        private String label;
        private int totalCount;
        private int enabledCount;
        private int customCount;
        private int disabledCount;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillCatalogSummaryDto {
        private int totalCount;
        private int enabledCount;
        private int disabledCount;
        private int builtinCount;
        private int modifiedBuiltinCount;
        private int customCount;
        @Builder.Default
        private List<SkillCategoryMetaDto> categories = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillCatalogEntryDto {
        private String skillKey;
        private String canonical;
        private String category;
        private String categoryLabel;
        @Builder.Default
        private List<String> aliases = new ArrayList<>();
        /** BUILTIN | BUILTIN_OVERRIDE | USER_ADDED | JD_DISCOVERED */
        private String source;
        private boolean enabled;
        private boolean builtin;
        private boolean modified;
        private String builtinCanonical;
        private String builtinCategory;
        @Builder.Default
        private List<String> builtinAliases = new ArrayList<>();
        private String updatedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillCatalogResponse {
        private boolean success;
        private boolean aiConfigured;
        private SkillCatalogSummaryDto summary;
        @Builder.Default
        private List<SkillCatalogEntryDto> items = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UpsertSkillRequest {
        /** 留空表示新增自定义词条；传入已有 skillKey 表示更新（含覆盖内置词条） */
        private String skillKey;
        private String canonical;
        private String category;
        @Builder.Default
        private List<String> aliases = new ArrayList<>();
        private Boolean enabled;
        /** 可选：USER_ADDED | JD_DISCOVERED */
        private String source;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ToggleSkillRequest {
        private boolean enabled;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MergeAliasesRequest {
        private String targetSkillKey;
        @Builder.Default
        private List<String> aliases = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ResetAllRequest {
        /** true = 仅还原内置词条的微调/停用并保留个人自建词条；false = 清空全部个人覆盖与自建词条 */
        @Builder.Default
        private boolean keepCustom = true;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillPackEntryDto {
        private String skillKey;
        private String canonical;
        private String category;
        @Builder.Default
        private List<String> aliases = new ArrayList<>();
        private Boolean enabled;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillPackDto {
        @Builder.Default
        private int schemaVersion = 1;
        private String exportedAt;
        private String packName;
        private String description;
        private String scope;
        @Builder.Default
        private List<SkillPackEntryDto> entries = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillPackImportRequest {
        private SkillPackDto pack;
        /** MERGE（默认，撞名时合并新增别名不破坏已有词）| OVERWRITE_CONFLICT（按词包覆盖大类/别名/启停） */
        @Builder.Default
        private String mode = "MERGE";
        @Builder.Default
        private boolean dryRun = true;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillPackImportItemDto {
        private String canonical;
        private String category;
        private String categoryLabel;
        /** ADD | MERGE_ALIAS | UPDATE | SKIP | INVALID */
        private String action;
        private String targetSkillKey;
        private String targetCanonical;
        @Builder.Default
        private List<String> addedAliases = new ArrayList<>();
        private String note;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillPackImportResponse {
        private boolean success;
        private boolean dryRun;
        private String mode;
        private int totalEntries;
        private int addedCount;
        private int mergedAliasCount;
        private int updatedCount;
        private int skippedCount;
        private int invalidCount;
        private String message;
        @Builder.Default
        private List<SkillPackImportItemDto> items = new ArrayList<>();
        private SkillCatalogSummaryDto summary;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillDiscoveryRequest {
        /** 可选：all / boss / zhilian / liepin / job51 */
        private String platform;
        /** 可选：仅扫描某个求职意向轨道下的岗位 */
        private Long trackId;
        /** 是否使用大模型按需提炼（需已配置 AI Key；为 false 或未配置 Key 时纯 0-Key 本地规则发现） */
        private boolean useAi;
        /** 最多返回候选条数（默认 30，上限 60） */
        private Integer limit;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillDiscoveryCandidateDto {
        private String term;
        private String suggestedCategory;
        private String suggestedCategoryLabel;
        private int jobCount;
        private double coveragePct;
        /** JOB_LABELS | JD_TEXT | AI_EXTRACTED */
        private String source;
        @Builder.Default
        private List<String> sampleJobTitles = new ArrayList<>();
        /** NEW_SKILL | MERGE_ALIAS */
        private String suggestedAction;
        private String suggestedTargetKey;
        private String suggestedTargetCanonical;
        @Builder.Default
        private List<String> suggestedAliases = new ArrayList<>();
        private String reason;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkillDiscoveryResponse {
        private boolean success;
        /** LOCAL_RULE | AI_ASSISTED */
        private String mode;
        private boolean aiConfigured;
        private boolean aiUsed;
        private String aiFallbackReason;
        private int scannedJobCount;
        private int jdValidCount;
        private String message;
        @Builder.Default
        private List<SkillDiscoveryCandidateDto> candidates = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BatchApplyDiscoveryItem {
        /** NEW_SKILL | MERGE_ALIAS */
        private String action;
        private String canonical;
        private String category;
        @Builder.Default
        private List<String> aliases = new ArrayList<>();
        private String targetSkillKey;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BatchApplyDiscoveryRequest {
        @Builder.Default
        private List<BatchApplyDiscoveryItem> items = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BatchApplyDiscoveryResponse {
        private boolean success;
        private int addedCount;
        private int mergedCount;
        private int skippedCount;
        private String message;
        private SkillCatalogSummaryDto summary;
    }
}
