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
 * PushPlus 个人微信轻推送通道（扫码关注即可获取 Token，免费额度友好，支持 Markdown）。
 */
@Component
public class PushPlusChannelSender implements NotificationChannelSender {

    public static final String ENDPOINT = "https://www.pushplus.plus/send";

    @Override
    public String channelType() {
        return NotificationModels.TYPE_PUSHPLUS;
    }

    @Override
    public String displayName() {
        return "PushPlus 微信推送";
    }

    @Override
    public Set<String> secretFieldNames() {
        return Set.of("token");
    }

    @Override
    public String validateConfig(Map<String, Object> config) {
        if (str(config, "token").isEmpty()) {
            return "请填写 PushPlus Token";
        }
        return null;
    }

    @Override
    public SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode) {
        String err = validateConfig(config);
        if (err != null) return SendResult.fail(err);
        try {
            String payload = buildPayload(config, message, stealthMode);
            HttpResponseData resp = postJson(ENDPOINT, payload, null);
            return checkJsonAcknowledgment("PushPlus", resp, 200, "code");
        } catch (Exception e) {
            return sendFailure("PushPlus", e);
        }
    }

    public static String buildPayload(Map<String, Object> config, NotificationMessage message, boolean stealthMode) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("token", str(config, "token"));
        body.put("title", message.effectiveTitle(stealthMode));
        String html = message.effectiveHtml(stealthMode);
        if (html != null && !html.isBlank()) {
            body.put("template", "html");
            body.put("content", truncateChars(html, 18000));
        } else {
            body.put("template", "markdown");
            body.put("content", truncateChars(message.effectiveMarkdown(stealthMode), 16000));
        }
        String topic = str(config, "topic");
        if (!topic.isEmpty()) {
            body.put("topic", topic);
        }
        String channel = str(config, "channel");
        if (!channel.isEmpty()) {
            body.put("channel", channel);
        }
        return MAPPER.writeValueAsString(body);
    }
}
