package com.zeqi.application.soe.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 央国企招聘（soe）岗位与公告主表实体（对应 SQLite 表 soe_data）。
 */
@Data
@TableName("soe_data")
public class SoeJobEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("job_key")
    private String jobKey;

    @TableField("source_id")
    private String sourceId;

    @TableField("source_engine")
    private String sourceEngine;

    @TableField("source_sub_platform")
    private String sourceSubPlatform;

    @TableField("official_domain")
    private String officialDomain;

    @TableField("entry_type")
    private String entryType; // JOB / NOTICE

    @TableField("company_name")
    private String companyName;

    @TableField("group_name")
    private String groupName;

    @TableField("company_nature")
    private String companyNature;

    @TableField("company_tier")
    private String companyTier;

    @TableField("job_name")
    private String jobName;

    @TableField("recruitment_type")
    private String recruitmentType; // CAMPUS / SOCIAL / INTERN / GENERAL

    @TableField("salary")
    private String salary;

    @TableField("location")
    private String location;

    @TableField("experience")
    private String experience;

    @TableField("degree")
    private String degree;

    @TableField("major_requirements")
    private String majorRequirements;

    @TableField("job_description")
    private String jobDescription;

    @TableField("job_labels")
    private String jobLabels;

    @TableField("risk_flags_json")
    private String riskFlagsJson;

    @TableField("job_url")
    private String jobUrl;

    @TableField("industry")
    private String industry;

    @TableField("company_scale")
    private String companyScale;

    @TableField("company_address")
    private String companyAddress;

    @TableField("introduce")
    private String introduce;

    @TableField("recruitment_status")
    private String recruitmentStatus;

    @TableField("published_at")
    private LocalDateTime publishedAt;

    @TableField("deadline_at")
    private LocalDateTime deadlineAt;

    @TableField("delivery_status")
    private String deliveryStatus;

    @TableField("delivered_at")
    private LocalDateTime deliveredAt;

    @TableField("delivered_at_unknown")
    private Integer deliveredAtUnknown;

    @TableField("first_seen_at")
    private LocalDateTime firstSeenAt;

    @TableField("last_seen_at")
    private LocalDateTime lastSeenAt;

    @TableField("seen_count")
    private Integer seenCount;

    @TableField("observation_status")
    private String observationStatus;

    @TableField("user_ignored")
    private Integer userIgnored;

    @TableField("user_archived")
    private Integer userArchived;

    @TableField("is_baseline")
    private Integer isBaseline;

    @TableField("closed_at")
    private LocalDateTime closedAt;

    @TableField("search_keywords")
    private String searchKeywords;

    @TableField("track_ids_json")
    private String trackIdsJson;

    @TableField("source_type")
    private String sourceType;

    @TableField("longitude")
    private Double longitude;

    @TableField("latitude")
    private Double latitude;

    @TableField("business_district")
    private String businessDistrict;

    @TableField("geo_source")
    private String geoSource;

    @TableField("deadline_notified_at")
    private LocalDateTime deadlineNotifiedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
