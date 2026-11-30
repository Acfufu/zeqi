package com.zeqi.application.notification.channel;

import com.zeqi.application.notification.dto.NotificationModels;
import com.zeqi.application.notification.dto.NotificationModels.NotificationMessage;
import com.zeqi.application.notification.dto.NotificationModels.SendResult;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.zeqi.application.notification.channel.HttpNotificationSupport.*;

/**
 * 通用 JSON Webhook 通道（适配自建服务 / n8n / HomeAssistant / Gotify / Telegram 代理等）。
 */
@Component
public class GenericWebhookChannelSender implements NotificationChannelSender {

    @Override
    public String channelType() {
        return NotificationModels.TYPE_WEBHOOK;
    }

    @Override
    public String displayName() {
        return "通用 JSON Webhook";
    }

    @Override
    public Set<String> secretFieldNames() {
        return Set.of("webhookUrl", "authToken");
    }

    @Override
    public String validateConfig(Map<String, Object> config) {
        return validateHttpUrl(str(config, "webhookUrl"), "Webhook URL");
    }

    @Override
    public SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode) {
        String err = validateConfig(config);
        if (err != null) return SendResult.fail(err);
        String url = str(config, "webhookUrl");
        String headerName = str(config, "authHeader");
        String authToken = str(config, "authToken");
        try {
            Map<String, String> headers = new LinkedHashMap<>();
            if (!authToken.isEmpty()) {
                String hName = headerName.isEmpty() ? "Authorization" : headerName;
                String hVal = ("Authorization".equalsIgnoreCase(hName) && !authToken.contains(" "))
                        ? ("Bearer " + authToken)
                        : authToken;
                headers.put(hName, hVal);
            }
            String payload = buildPayload(message, stealthMode);
            HttpResponseData resp = postJson(url, payload, headers);
            if (!resp.is2xx()) {
                return SendResult.fail("Webhook HTTP " + resp.statusCode());
            }
            return SendResult.ok("Webhook 推送成功（HTTP " + resp.statusCode() + "）");
        } catch (Exception e) {
            return sendFailure("Webhook", e);
        }
    }

    public static String buildPayload(NotificationMessage message, boolean stealthMode) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("source", "ZeQi");
        body.put("eventType", message.getEventType());
        body.put("eventScope", message.getEventScope());
        body.put("stealthMode", stealthMode);
        body.put("title", message.effectiveTitle(stealthMode));
        body.put("markdown", message.effectiveMarkdown(stealthMode));
        body.put("text", message.effectivePlainText(stealthMode));
        if (!stealthMode && message.getLinkUrl() != null && !message.getLinkUrl().isBlank()) {
            body.put("linkUrl", message.getLinkUrl());
        }
        body.put("timestamp", Instant.now().toString());
        return MAPPER.writeValueAsString(body);
    }
}
