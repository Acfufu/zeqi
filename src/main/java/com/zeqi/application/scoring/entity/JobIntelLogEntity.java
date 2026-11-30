package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * M3：岗位一线沟通与面试一手情报日志（平台无关，按 platform + job_key 锚定）。
 */
@Data
@TableName("job_intel_log")
public class JobIntelLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("platform")
    private String platform;

    @TableField("job_key")
    private String jobKey;

    @TableField("source_row_id")
    private Long sourceRowId;

    /** HR_CHAT | INTERVIEW_ROUND_1 | INTERVIEW_ROUND_2 | INTERVIEW_HR | OFFER_TERMS | USER_INVESTIGATION */
    @TableField("source_type")
    private String sourceType;

    @TableField("title")
    private String title;

    @TableField("content")
    private String content;

    @TableField("qa_answers_json")
    private String qaAnswersJson;

    @TableField("structured_facts_json")
    private String structuredFactsJson;

    @TableField("images_json")
    private String imagesJson;

    @TableField("created_at")
    private String createdAt;

    @TableField("updated_at")
    private String updatedAt;
}
