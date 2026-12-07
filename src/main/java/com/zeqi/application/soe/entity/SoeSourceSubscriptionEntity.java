package com.zeqi.application.soe.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 央国企数据源用户订阅勾选与单源健康熔断态实体（表 soe_source_subscription）。
 */
@Data
@TableName("soe_source_subscription")
public class SoeSourceSubscriptionEntity {

    @TableId(value = "source_id", type = IdType.INPUT)
    private String sourceId;

    @TableField("enabled")
    private Integer enabled;

    @TableField("is_custom")
    private Integer isCustom;

    @TableField("custom_name")
    private String customName;

    @TableField("custom_engine")
    private String customEngine; // BEISEN_ZHIYE / DAYEE_WECRUIT / RSS_FEED

    @TableField("custom_tenant")
    private String customTenant;

    @TableField("custom_url")
    private String customUrl;

    @TableField("custom_industry")
    private String customIndustry;

    @TableField("custom_province")
    private String customProvince;

    @TableField("last_attempt_at")
    private LocalDateTime lastAttemptAt;

    @TableField("last_success_at")
    private LocalDateTime lastSuccessAt;

    @TableField("last_fetched_count")
    private Integer lastFetchedCount;

    @TableField("consecutive_failures")
    private Integer consecutiveFailures;

    @TableField("auto_paused")
    private Integer autoPaused;

    @TableField("last_error")
    private String lastError;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
