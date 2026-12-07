package com.zeqi.application.soe.collector;

import com.zeqi.application.soe.dto.SoeModels.SoeConfigDto;
import com.zeqi.application.soe.dto.SoeModels.SourceItemView;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * 央国企招聘纯 HTTP 采集引擎统一策略契约。
 */
public interface SoeCollector {

    /** 返回本采集器支持的引擎标识（见 SoeModels.ENGINE_*） */
    boolean supports(String engine);

    /**
     * 按给定数据源定义与全局配置执行一次低频采集。
     */
    List<CollectedSoeItem> collect(
            SourceItemView source,
            SoeConfigDto config,
            List<String> targetCities,
            List<String> trackKeywords,
            BooleanSupplier stopRequested
    ) throws Exception;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    class CollectedSoeItem {
        private String jobKey;
        private String legacyImportKey;
        private String positionCode;
        private String sourceId;
        private String sourceEngine;
        private String sourceSubPlatform;
        private String officialDomain;
        private String entryType;          // JOB / NOTICE
        private String companyName;
        private String groupName;
        private String companyNature;
        private String companyTier;
        private String jobName;
        private String recruitmentType;    // CAMPUS / SOCIAL / INTERN / GENERAL
        private String salary;
        private String location;
        private String experience;
        private String degree;
        private String majorRequirements;
        private String jobDescription;
        @Builder.Default
        private List<String> jobLabels = new ArrayList<>();
        private String jobUrl;
        private String industry;
        private String companyScale;
        private String companyAddress;
        private String introduce;
        private String recruitmentStatus;
        private LocalDateTime publishedAt;
        private LocalDateTime deadlineAt;
        private String matchedKeyword;     // 若由关键词检索命中，记录该词
        private String sourceType;         // KEYWORD_SEARCH / SOURCE_SUBSCRIPTION
    }
}
