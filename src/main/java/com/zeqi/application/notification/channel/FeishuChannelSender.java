package com.zeqi.application.notification.channel;

import com.zeqi.application.notification.dto.NotificationModels;
import com.zeqi.application.notification.dto.NotificationModels.NotificationMessage;
import com.zeqi.application.notification.dto.NotificationModels.SendResult;
import org.springframework.stereotype.Component;

import java.util.*;

import static com.zeqi.application.notification.channel.HttpNotificationSupport.*;

/**
 * 飞书自定义群机器人通道（使用美观的 interactive 卡片 + 可选 HMAC-SHA256 签名校验）。
 */
@Component
public class FeishuChannelSender implements NotificationChannelSender {

    @Override
    public String channelType() {
        return NotificationModels.TYPE_FEISHU;
    }

    @Override
    public String displayName() {
        return "飞书机器人";
    }

    @Override
    public Set<String> secretFieldNames() {
        return Set.of("webhookUrl", "secret");
    }

    @Override
    public String validateConfig(Map<String, Object> config) {
        return validateHttpUrl(str(config, "webhookUrl"), "飞书 Webhook URL");
    }

    @Override
    public SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode) {
        String err = validateConfig(config);
        if (err != null) return SendResult.fail(err);
        String url = str(config, "webhookUrl");
        String secret = str(config, "secret");
        try {
            long tsSeconds = System.currentTimeMillis() / 1000L;
            String payload = buildPayload(message, stealthMode, secret, tsSeconds);
            HttpResponseData resp = postJson(url, payload, null);
            return checkJsonAcknowledgment("飞书", resp, 0, "code", "StatusCode");
        } catch (Exception e) {
            return sendFailure("飞书", e);
        }
    }

    /**
     * 飞书自定义机器人签名规范：
     * stringToSign = timestamp + "\n" + secret；以 stringToSign 为 HMAC-SHA256 密钥对空串签名并 Base64。
     */
    public static String computeSign(long timestampSeconds, String secret) {
        String key = timestampSeconds + "\n" + secret;
        return hmacSha256Base64(key, "");
    }

    public static String buildPayload(NotificationMessage message, boolean stealthMode, String secret, long tsSeconds) throws Exception {
        String title = message.effectiveTitle(stealthMode);
        String md = truncateChars(message.effectiveMarkdown(stealthMode), 4000);
        String template = NotificationModels.SCOPE_SYSTEM_ALERT.equals(message.getEventScope()) ? "orange" : "turquoise";

        Map<String, Object> header = new LinkedHashMap<>();
        header.put("template", template);
        header.put("title", Map.of("tag", "plain_text", "content", title));

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("config", Map.of("wide_screen_mode", true));
        card.put("header", header);
        card.put("elements", List.of(Map.of("tag", "markdown", "content", md)));

        Map<String, Object> body = new LinkedHashMap<>();
        if (secret != null && !secret.isBlank()) {
            body.put("timestamp", String.valueOf(tsSeconds));
            body.put("sign", computeSign(tsSeconds, secret.trim()));
        }
        body.put("msg_type", "interactive");
        body.put("card", card);
        return MAPPER.writeValueAsString(body);
    }
}
