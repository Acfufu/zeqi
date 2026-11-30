package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 「求职岗位（Job Track）」主表实体。
 * <p>
 * 面向“单账号同时求职 2~4 个不同方向岗位”的核心中枢：
 * 每个求职岗位 1:1 关联一份独立偏好与 10 维权重档案（profile_id），
 * 绑定简历中心母版（resume_id）、勾选投放招聘平台（platforms_json）、
 * 专属开场白覆盖（say_hi_override）与同平台单账号串行轮转配额权重（quota_weight）。
 */
@Data
@TableName("job_track")
public class JobTrackEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("name")
    private String name;

    @TableField("color_tag")
    private String colorTag; // celadon / indigo / amber / plum / slate

    @TableField("enabled")
    private Integer enabled; // 1 = 启用, 0 = 暂停

    @TableField("is_default")
    private Integer isDefault; // 1 = 默认主岗, 0 = 否

    @TableField("priority")
    private Integer priority; // 越小优先级越高

    @TableField("quota_weight")
    private Integer quotaWeight; // 1..5，同平台单账号公平切分风控日配额权重

    @TableField("resume_id")
    private Long resumeId; // 绑定简历中心原版母版 user_resume.id

    @TableField("profile_id")
    private Long profileId; // 1:1 关联 user_preference_profile.id

    @TableField("platforms_json")
    private String platformsJson; // JSON array, e.g. ["boss","liepin"]

    @TableField("search_keywords_json")
    private String searchKeywordsJson; // JSON array of track-specific search keywords

    @TableField("say_hi_override")
    private String sayHiOverride; // 岗位级专属开场白覆写（留空则走绑定母版 summary_text）

    @TableField("auto_greet")
    private Integer autoGreet; // 默认 0（严格遵守全平台默认纯采集铁律）

    @TableField("last_run_at")
    private LocalDateTime lastRunAt; // 最近一次采集执行时间（供 Weighted Round-Robin 公平轮转）

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
