package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 各平台自选求职期望同步状态表（用于 6 小时登录自动同步节流、状态展示与首次自动启用防覆写）。
 */
@Data
@TableName("platform_expectation_sync_state")
public class PlatformExpectationSyncStateEntity {

    @TableId(type = IdType.INPUT)
    @TableField("platform")
    private String platform;

    @TableField("last_synced_at")
    private LocalDateTime lastSyncedAt;

    @TableField("last_status")
    private String lastStatus;

    @TableField("last_message")
    private String lastMessage;

    @TableField("detected_count")
    private Integer detectedCount;

    /** 是否已执行过“首次探测到自选期望后自动开启 enable_expect_feed”（1=已执行，避免覆盖用户后续手动关闭） */
    @TableField("auto_enabled_once")
    private Integer autoEnabledOnce;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
