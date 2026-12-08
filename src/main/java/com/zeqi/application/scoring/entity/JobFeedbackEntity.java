package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * M3（Issue #5）：用户忽略/拉黑岗位原因反馈日志（纯本地表，绝不入纯净模板库白名单）。
 */
@Data
@TableName("job_feedback_log")
public class JobFeedbackEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("platform")
    private String platform;

    @TableField("job_key")
    private String jobKey;

    @TableField("source_row_id")
    private Long sourceRowId;

    @TableField("track_id")
    private Long trackId;

    /** IGNORE / BLACKLIST_COMPANY */
    @TableField("action_type")
    private String actionType;

    /** SALARY_LOW / ROLE_MISMATCH / LOCATION_BAD / COMPANY_RISK / THRESHOLD_MISMATCH / OTHER */
    @TableField("reason_code")
    private String reasonCode;

    @TableField("reason_note")
    private String reasonNote;

    @TableField("company_name")
    private String companyName;

    @TableField("job_name")
    private String jobName;

    @TableField("industry")
    private String industry;

    @TableField("company_scale")
    private String companyScale;

    @TableField("salary_median_k")
    private Double salaryMedianK;

    @TableField("created_at")
    private LocalDateTime createdAt;
}
