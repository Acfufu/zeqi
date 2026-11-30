package com.zeqi.application.notification.channel;

import com.zeqi.application.notification.dto.NotificationModels;
import com.zeqi.application.notification.dto.NotificationModels.NotificationMessage;
import com.zeqi.application.notification.dto.NotificationModels.SendResult;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.zeqi.application.notification.channel.HttpNotificationSupport.*;

/**
 * 企业微信群机器人 Webhook 通道（完全兼容原 Bot 行为，自动按 3900 UTF-8 字节安全截断）。
 */
@Component
public class WeComChannelSender implements NotificationChannelSender {

    @Override
    public String channelType() {
        return NotificationModels.TYPE_WECOM;
    }

    @Override
    public String displayName() {
        return "企业微信机器人";
    }

    @Override
    public Set<String> secretFieldNames() {
        return Set.of("webhookUrl");
    }

    @Override
    public String validateConfig(Map<String, Object> config) {
        return validateHttpUrl(str(config, "webhookUrl"), "企业微信 Webhook URL");
    }

    @Override
    public SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode) {
        String err = validateConfig(config);
        if (err != null) return SendResult.fail(err);
        String url = str(config, "webhookUrl");
        try {
            String payload = buildPayload(message, stealthMode);
            HttpResponseData resp = postJson(url, payload, null);
            return checkJsonAcknowledgment("企业微信", resp, 0, "errcode");
        } catch (Exception e) {
            return sendFailure("企业微信", e);
        }
    }

    public static String buildPayload(NotificationMessage message, boolean stealthMode) throws Exception {
        String title = message.effectiveTitle(stealthMode);
        String md = message.effectiveMarkdown(stealthMode);
        String content = md.startsWith("#") ? md : ("## " + title + "\n" + md);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("msgtype", "markdown");
        body.put("markdown", Map.of("content", truncateUtf8(content, 3900)));
        return MAPPER.writeValueAsString(body);
    }
}
