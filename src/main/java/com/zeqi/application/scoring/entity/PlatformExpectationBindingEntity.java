package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 跨平台自选求职期望与择栖求职岗位轨道映射实体（T-18）。
 * <p>
 * 支持 N:1 映射（多条平台期望可归属同一个择栖 JobTrack），且平台侧修改/删除时
 * 仅刷新本表元数据与 removed_on_platform 标记，绝不覆盖用户本地精调的 10 维偏好权重或删除历史岗位。
 */
@Data
@TableName("platform_expectation_binding")
public class PlatformExpectationBindingEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("platform")
    private String platform;

    @TableField("expect_id")
    private String expectId;

    @TableField("expect_label")
    private String expectLabel;

    @TableField("position_name")
    private String positionName;

    @TableField("position_code")
    private String positionCode;

    @TableField("city_name")
    private String cityName;

    @TableField("city_code")
    private String cityCode;

    @TableField("salary_desc")
    private String salaryDesc;

    @TableField("salary_min_k")
    private Integer salaryMinK;

    @TableField("salary_max_k")
    private Integer salaryMaxK;

    @TableField(value = "matching_feed_path", updateStrategy = FieldStrategy.ALWAYS)
    private String matchingFeedPath;

    /** 绑定的择栖求职岗位轨道 ID（可空，支持多条平台期望绑定到同一轨道） */
    @TableField("track_id")
    private Long trackId;

    /** 是否参与平台自选期望推荐流采集（1=启用，0=停用） */
    @TableField("enabled")
    private Integer enabled;

    /** 平台侧是否已删除该期望（1=平台已移除，自动停用但不删本地轨道与历史数据） */
    @TableField("removed_on_platform")
    private Integer removedOnPlatform;

    /** 用户是否已在择栖手动移除/关闭导入（1=不再自动重新创建轨道，支持在配置页手动恢复） */
    @TableField("dismissed")
    private Integer dismissed;

    /** 用户已手动选择或解除轨道绑定。 */
    @TableField("manual_bound")
    private Integer manualBound;

    @TableField("last_detected_at")
    private LocalDateTime lastDetectedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
