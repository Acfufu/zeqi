package com.zeqi.application.soe.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 央国企招聘（soe）单行巡检与拉取偏好配置实体（表 soe_config，固定 id=1）。
 */
@Data
@TableName("soe_config")
public class SoeConfigEntity {

    @TableId(type = IdType.INPUT)
    private Long id;

    @TableField("monitor_enabled")
    private Integer monitorEnabled;

    @TableField("monitor_interval_minutes")
    private Integer monitorIntervalMinutes;

    @TableField("monitor_active_hours")
    private String monitorActiveHours;

    @TableField("target_cities_json")
    private String targetCitiesJson;

    @TableField("iguopin_city_wide_fetch")
    private Integer iguopinCityWideFetch;

    @TableField("iguopin_keyword_fetch")
    private Integer iguopinKeywordFetch;

    @TableField("ncss_include_unclassified")
    private Integer ncssIncludeUnclassified;

    @TableField("ncss_include_private")
    private Integer ncssIncludePrivate;

    @TableField("recruitment_types_json")
    private String recruitmentTypesJson;

    @TableField("iguopin_max_scan_per_city")
    private Integer iguopinMaxScanPerCity;

    @TableField("iguopin_max_scan_per_keyword")
    private Integer iguopinMaxScanPerKeyword;

    @TableField("ncss_max_scan_per_city")
    private Integer ncssMaxScanPerCity;

    @TableField("ats_max_jobs_per_source")
    private Integer atsMaxJobsPerSource;

    @TableField("deadline_remind_days")
    private Integer deadlineRemindDays;

    @TableField("auto_archive_expired")
    private Integer autoArchiveExpired;

    @TableField("catalog_remote_url")
    private String catalogRemoteUrl;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
