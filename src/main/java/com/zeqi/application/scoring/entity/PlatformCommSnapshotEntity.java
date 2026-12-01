package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 跨平台只读沟通与投递进展快照实体（T-16）。
 * 按 (platform, external_thread_key) 唯一锚定各平台的会话或投递反馈记录。
 */
@Data
@TableName("platform_comm_snapshot")
public class PlatformCommSnapshotEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("platform")
    private String platform;

    @TableField("external_thread_key")
    private String externalThreadKey;

    @TableField("external_job_key")
    private String externalJobKey;

    @TableField("matched_job_key")
    private String matchedJobKey;

    @TableField("matched_source_row_id")
    private Long matchedSourceRowId;

    @TableField("company_name")
    private String companyName;

    @TableField("job_name")
    private String jobName;

    @TableField("salary_text")
    private String salaryText;

    @TableField("hr_name")
    private String hrName;

    @TableField("hr_title")
    private String hrTitle;

    /** APPLIED / VIEWED / INTERESTED / REPLIED / INTERVIEW_INVITED / REJECTED */
    @TableField("comm_status")
    private String commStatus;

    @TableField("comm_status_label")
    private String commStatusLabel;

    @TableField("unread_count")
    private Integer unreadCount;

    @TableField("last_message_preview")
    private String lastMessagePreview;

    @TableField("last_message_from_hr")
    private Integer lastMessageFromHr;

    @TableField("last_activity_at")
    private LocalDateTime lastActivityAt;

    @TableField("last_activity_label")
    private String lastActivityLabel;

    @TableField("external_url")
    private String externalUrl;

    /** AUTO_LINKED / CLAIMED / PENDING / DISMISSED */
    @TableField("claim_status")
    private String claimStatus;

    @TableField("raw_source")
    private String rawSource;

    @TableField("last_synced_at")
    private LocalDateTime lastSyncedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
