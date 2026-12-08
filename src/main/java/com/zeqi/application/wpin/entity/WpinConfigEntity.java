package com.zeqi.application.wpin.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * M6：外聘网（wpin）采集与巡检配置表实体（单行配置 id=1）。
 */
@Data
@TableName("wpin_config")
public class WpinConfigEntity {

    @TableId
    private Long id;

    @TableField("monitor_enabled")
    private Integer monitorEnabled;

    @TableField("monitor_interval_minutes")
    private Integer monitorIntervalMinutes;

    @TableField("monitor_active_hours")
    private String monitorActiveHours;

    @TableField("keywords_json")
    private String keywordsJson;

    @TableField("target_regions_json")
    private String targetRegionsJson;

    @TableField("max_jobs_per_keyword")
    private Integer maxJobsPerKeyword;

    @TableField("detail_budget_per_run")
    private Integer detailBudgetPerRun;

    @TableField("daily_detail_budget")
    private Integer dailyDetailBudget;

    @TableField("daily_detail_used")
    private Integer dailyDetailUsed;

    @TableField("daily_detail_date")
    private String dailyDetailDate;

    @TableField("pending_queue_limit")
    private Integer pendingQueueLimit;

    @TableField("pending_queue_resume_limit")
    private Integer pendingQueueResumeLimit;

    @TableField("enable_expect_feed")
    private Integer enableExpectFeed;

    @TableField("enable_keyword_search")
    private Integer enableKeywordSearch;

    @TableField("monitor_max_scan")
    private Integer monitorMaxScan;

    @TableField("full_max_scan")
    private Integer fullMaxScan;

    @TableField("manual_batch_deliver_limit")
    private Integer manualBatchDeliverLimit;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
