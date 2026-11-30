package com.zeqi.application.notification.channel;

import com.zeqi.application.notification.dto.NotificationModels.NotificationMessage;
import com.zeqi.application.notification.dto.NotificationModels.SendResult;

import java.util.Map;
import java.util.Set;

/**
 * 统一通知通道发送器接口（新增推送通道只需实现并注册为 Spring Bean）。
 */
public interface NotificationChannelSender {

    /** 通道类型常量，如 EMAIL_SMTP / WECOM / FEISHU / DINGTALK / BARK / PUSHPLUS / SERVERCHAN / WEBHOOK */
    String channelType();

    /** 中文展示名 */
    String displayName();

    /** 属于敏感凭据的配置字段名（保存更新时若前端留空则保留原值，前端渲染默认遮蔽） */
    default Set<String> secretFieldNames() {
        return Set.of();
    }

    /** 校验通道配置，合法返回 null，非法返回中文错误提示 */
    String validateConfig(Map<String, Object> config);

    /** 发送通知消息 */
    SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode);
}
