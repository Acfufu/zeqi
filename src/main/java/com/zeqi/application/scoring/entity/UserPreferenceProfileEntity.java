package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户求职偏好问卷与权重配置表实体
 */
@Data
@TableName("user_preference_profile")
public class UserPreferenceProfileEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("is_active")
    private Integer isActive;

    @TableField("preset_mode")
    private String presetMode; // BALANCED / HIGH_PAY / STABLE / GROWTH / CUSTOM

    @TableField("profile_input_hash")
    private String profileInputHash;

    @TableField("scoring_revision")
    private Long scoringRevision;

    @TableField("target_roles_json")
    private String targetRolesJson;

    @TableField("target_level")
    private String targetLevel; // JUNIOR / MID / SENIOR / STAFF_EXPERT / MANAGER

    @TableField("core_skills_json")
    private String coreSkillsJson;

    @TableField("bonus_skills_json")
    private String bonusSkillsJson;

    @TableField("resume_text")
    private String resumeText;

    @TableField(value = "expected_salary_min_k", updateStrategy = FieldStrategy.ALWAYS)
    private Integer expectedSalaryMinK;

    @TableField(value = "expected_salary_max_k", updateStrategy = FieldStrategy.ALWAYS)
    private Integer expectedSalaryMaxK;

    @TableField(value = "hard_floor_salary_k", updateStrategy = FieldStrategy.ALWAYS)
    private Integer hardFloorSalaryK;

    @TableField("home_city")
    private String homeCity;

    @TableField("preferred_districts_json")
    private String preferredDistrictsJson;

    @TableField("remote_preference")
    private String remotePreference; // ANY / PREFER_REMOTE / ONSITE_ONLY

    @TableField("subjective_ratio")
    private Double subjectiveRatio;

    @TableField("weights_json")
    private String weightsJson;

    @TableField("dimension_stars_json")
    private String dimensionStarsJson;

    @TableField("hard_veto_rules_json")
    private String hardVetoRulesJson;

    @TableField("unseen_warn_days")
    private Integer unseenWarnDays;

    @TableField("unseen_demote_days")
    private Integer unseenDemoteDays;

    @TableField("sync_with_boss_config")
    private Integer syncWithBossConfig;

    @TableField("preferred_industries_json")
    private String preferredIndustriesJson;

    @TableField("preferred_scales_json")
    private String preferredScalesJson;

    @TableField("preferred_stages_json")
    private String preferredStagesJson;

    @TableField("preferred_degrees_json")
    private String preferredDegreesJson;

    @TableField("preferred_experiences_json")
    private String preferredExperiencesJson;

    @TableField("job_type")
    private String jobType;

    @TableField("filter_dead_hr")
    private Integer filterDeadHr;

    @TableField("user_degree")
    private String userDegree;

    @TableField("exclude_keywords_json")
    private String excludeKeywordsJson;

    @TableField("active_resume_id")
    private Long activeResumeId;

    @TableField("greeting_introduce")
    private String greetingIntroduce;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
