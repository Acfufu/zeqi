package com.zeqi.application.notification.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("notification_delivery_log")
public class NotificationDeliveryLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("event_type")
    private String eventType;

    @TableField("dedup_key")
    private String dedupKey;

    @TableField("channel_id")
    private Long channelId;

    @TableField("channel_name")
    private String channelName;

    @TableField("channel_type")
    private String channelType;

    private String title;

    private String summary;

    private String status;

    @TableField("error_message")
    private String errorMessage;

    @TableField("created_at")
    private String createdAt;
}
