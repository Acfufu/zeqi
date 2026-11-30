package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * M3：AI 深度评估历史版本快照表（支撑增量重评 Score Diff 与演化轨迹）。
 */
@Data
@TableName("job_evaluation_history")
public class JobEvaluationHistoryEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("platform")
    private String platform;

    @TableField("job_key")
    private String jobKey;

    @TableField("track_id")
    private Long trackId;

    @TableField("revision_no")
    private Integer revisionNo;

    /** INITIAL_AI_DEEP | INTEL_REEVAL | MANUAL_REEVAL */
    @TableField("trigger_reason")
    private String triggerReason;

    @TableField("intel_count")
    private Integer intelCount;

    @TableField("total_score")
    private Double totalScore;

    @TableField("subjective_score")
    private Double subjectiveScore;

    @TableField("objective_score")
    private Double objectiveScore;

    @TableField("risk_penalty")
    private Double riskPenalty;

    @TableField("grade")
    private String grade;

    @TableField("quadrant_label")
    private String quadrantLabel;

    @TableField("coverage_ratio")
    private Double coverageRatio;

    @TableField("dimension_scores_json")
    private String dimensionScoresJson;

    @TableField("red_flags_json")
    private String redFlagsJson;

    @TableField("interview_questions_json")
    private String interviewQuestionsJson;

    @TableField("delta_summary_json")
    private String deltaSummaryJson;

    @TableField("model_used")
    private String modelUsed;

    @TableField("analyzed_at")
    private String analyzedAt;

    @TableField("created_at")
    private String createdAt;
}
