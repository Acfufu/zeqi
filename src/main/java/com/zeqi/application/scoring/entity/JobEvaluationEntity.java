package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 岗位评分与分析报告实体（按 platform + job_key + eval_stage 分阶段保存快照）
 */
@Data
@TableName("job_evaluation")
public class JobEvaluationEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("platform")
    private String platform;

    @TableField("source_row_id")
    private Long sourceRowId;

    @TableField("job_key")
    private String jobKey;

    @TableField("company_name")
    private String companyName;

    @TableField("eval_stage")
    private String evalStage; // PRE_SCREEN / AI_DEEP

    @TableField("track_id")
    private Long trackId; // 所属求职岗位轨道 ID（默认 1，支持同岗多方向独立评分）

    @TableField("total_score")
    private Double totalScore;

    @TableField(value = "subjective_score", updateStrategy = FieldStrategy.ALWAYS)
    private Double subjectiveScore;

    @TableField(value = "objective_score", updateStrategy = FieldStrategy.ALWAYS)
    private Double objectiveScore;

    @TableField("risk_penalty")
    private Double riskPenalty;

    @TableField("grade")
    private String grade; // S / A / B / C / D

    @TableField("quadrant_label")
    private String quadrantLabel;

    @TableField("veto_triggered")
    private Integer vetoTriggered;

    @TableField("veto_reasons_json")
    private String vetoReasonsJson;

    @TableField("coverage_ratio")
    private Double coverageRatio;

    @TableField("overall_confidence")
    private String overallConfidence;

    @TableField("recommend_reasons_json")
    private String recommendReasonsJson;

    @TableField("dimension_scores_json")
    private String dimensionScoresJson;

    @TableField("signals_json")
    private String signalsJson;

    @TableField("red_flags_json")
    private String redFlagsJson;

    @TableField("pros_cons_json")
    private String prosConsJson;

    @TableField("interview_questions_json")
    private String interviewQuestionsJson;

    @TableField("interview_prep_json")
    private String interviewPrepJson;

    @TableField("resume_tailor_json")
    private String resumeTailorJson;

    @TableField("company_snapshot_json")
    private String companySnapshotJson;

    @TableField("tailored_greeting")
    private String tailoredGreeting;

    @TableField("profile_input_hash")
    private String profileInputHash;

    @TableField(value = "ai_resume_input_hash", updateStrategy = FieldStrategy.ALWAYS)
    private String aiResumeInputHash;

    @TableField("ai_intel_input_hash")
    private String aiIntelInputHash;

    @TableField("scoring_revision")
    private Long scoringRevision;

    @TableField("company_cache_version")
    private Integer companyCacheVersion;

    @TableField("company_research_key")
    private String companyResearchKey;

    @TableField("stale_flag")
    private Integer staleFlag;

    @TableField("model_used")
    private String modelUsed;

    @TableField("prompt_version")
    private String promptVersion;

    @TableField("analyzed_at")
    private LocalDateTime analyzedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
