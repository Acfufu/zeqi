package com.zeqi.application.notification.channel;

import com.zeqi.application.notification.dto.NotificationModels;
import com.zeqi.application.notification.dto.NotificationModels.NotificationMessage;
import com.zeqi.application.notification.dto.NotificationModels.SendResult;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.zeqi.application.notification.channel.HttpNotificationSupport.*;

/**
 * 钉钉自定义群机器人通道（支持 Markdown + 可选加签 HMAC-SHA256 + 可选自定义关键词前缀）。
 */
@Component
public class DingTalkChannelSender implements NotificationChannelSender {

    @Override
    public String channelType() {
        return NotificationModels.TYPE_DINGTALK;
    }

    @Override
    public String displayName() {
        return "钉钉机器人";
    }

    @Override
    public Set<String> secretFieldNames() {
        return Set.of("webhookUrl", "secret");
    }

    @Override
    public String validateConfig(Map<String, Object> config) {
        return validateHttpUrl(str(config, "webhookUrl"), "钉钉 Webhook URL");
    }

    @Override
    public SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode) {
        String err = validateConfig(config);
        if (err != null) return SendResult.fail(err);
        String url = str(config, "webhookUrl");
        String secret = str(config, "secret");
        String keyword = str(config, "keyword");
        try {
            String targetUrl = appendSignIfNeeded(url, secret, System.currentTimeMillis());
            String payload = buildPayload(message, stealthMode, keyword);
            HttpResponseData resp = postJson(targetUrl, payload, null);
            return checkJsonAcknowledgment("钉钉", resp, 0, "errcode");
        } catch (Exception e) {
            return sendFailure("钉钉", e);
        }
    }

    /**
     * 钉钉加签规范：timestamp + "\n" + secret 用 secret 作密钥做 HmacSHA256 -> Base64 -> URL Encode。
     */
    public static String appendSignIfNeeded(String baseUrl, String secret, long timestampMillis) {
        if (secret == null || secret.isBlank()) {
            return baseUrl;
        }
        String stringToSign = timestampMillis + "\n" + secret.trim();
        String base64 = hmacSha256Base64(secret.trim(), stringToSign);
        String encoded = URLEncoder.encode(base64, StandardCharsets.UTF_8);
        String sep = baseUrl.contains("?") ? "&" : "?";
        return baseUrl + sep + "timestamp=" + timestampMillis + "&sign=" + encoded;
    }

    public static String buildPayload(NotificationMessage message, boolean stealthMode, String keyword) throws Exception {
        String rawTitle = message.effectiveTitle(stealthMode);
        String title = (keyword != null && !keyword.isBlank() && !rawTitle.contains(keyword.trim()))
                ? ("[" + keyword.trim() + "] " + rawTitle)
                : rawTitle;
        String md = message.effectiveMarkdown(stealthMode);
        String text = md.startsWith("#") ? md : ("### " + title + "\n\n" + md);
        if (keyword != null && !keyword.isBlank() && !text.contains(keyword.trim())) {
            text = "[" + keyword.trim() + "]\n\n" + text;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("msgtype", "markdown");
        body.put("markdown", Map.of(
                "title", title,
                "text", truncateChars(text, 4000)
        ));
        return MAPPER.writeValueAsString(body);
    }
}
