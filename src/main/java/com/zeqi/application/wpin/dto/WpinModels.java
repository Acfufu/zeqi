package com.zeqi.application.wpin.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

public final class WpinModels {

    private WpinModels() {}

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class WpinConfigDto {
        @Builder.Default
        private boolean monitorEnabled = false;
        @Builder.Default
        private int monitorIntervalMinutes = 120;
        @Builder.Default
        private String monitorActiveHours = "08:00-23:00";
        @Builder.Default
        private List<String> keywords = new ArrayList<>();
        @Builder.Default
        private List<String> targetRegions = new ArrayList<>();
        @Builder.Default
        private int maxJobsPerKeyword = 60;
        @Builder.Default
        private int detailBudgetPerRun = 30;
        @Builder.Default
        private int dailyDetailBudget = 150;
        private int dailyDetailUsed;
        private String dailyDetailDate;
        /** 默认关闭水位闸（0），可按需开启 */
        @Builder.Default
        private int pendingQueueLimit = 0;
        @Builder.Default
        private int pendingQueueResumeLimit = 0;
        @Builder.Default
        private boolean enableExpectFeed = false;
        @Builder.Default
        private boolean enableKeywordSearch = true;
        @Builder.Default
        private int monitorMaxScan = 40;
        @Builder.Default
        private int fullMaxScan = 100;
        @Builder.Default
        private int manualBatchDeliverLimit = 10;
    }
}
