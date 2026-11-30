package com.zeqi.application.notification.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("notification_channel")
public class NotificationChannelEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    @TableField("channel_type")
    private String channelType;

    private Integer enabled;

    @TableField("config_json")
    private String configJson;

    @TableField("event_scopes_json")
    private String eventScopesJson;

    @TableField("privacy_mode")
    private String privacyMode;

    @TableField(value = "last_test_status", updateStrategy = FieldStrategy.ALWAYS)
    private String lastTestStatus;

    @TableField(value = "last_test_message", updateStrategy = FieldStrategy.ALWAYS)
    private String lastTestMessage;

    @TableField(value = "last_test_at", updateStrategy = FieldStrategy.ALWAYS)
    private String lastTestAt;

    @TableField("created_at")
    private String createdAt;

    @TableField("updated_at")
    private String updatedAt;
}
