package com.zeqi.application.scoring.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台只读沟通进展同步状态与冷却记录（T-16）。
 */
@Data
@TableName("platform_comm_sync_state")
public class PlatformCommSyncStateEntity {

    @TableId(value = "platform", type = IdType.INPUT)
    private String platform;

    @TableField("last_synced_at")
    private LocalDateTime lastSyncedAt;

    /** SUCCESS / SKIPPED_NOT_LOGGED_IN / SKIPPED_COOLDOWN / RISK_PAUSED / ERROR */
    @TableField("last_status")
    private String lastStatus;

    @TableField("last_message")
    private String lastMessage;

    @TableField("fetched_count")
    private Integer fetchedCount;

    @TableField("unread_total")
    private Integer unreadTotal;

    @TableField("auto_advanced_count")
    private Integer autoAdvancedCount;

    @TableField("pending_inbox_count")
    private Integer pendingInboxCount;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
