package com.zeqi.application.notification.channel;

import com.zeqi.application.notification.dto.NotificationModels;
import com.zeqi.application.notification.dto.NotificationModels.NotificationMessage;
import com.zeqi.application.notification.dto.NotificationModels.SendResult;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.zeqi.application.notification.channel.HttpNotificationSupport.*;

/**
 * Server酱（兼容 Turbo 版 SCT... 与 Server酱³ sctp... 自动路由）微信/手机推送通道。
 */
@Component
public class ServerChanChannelSender implements NotificationChannelSender {

    private static final Pattern TURBO_KEY_PATTERN = Pattern.compile("SCT[A-Za-z0-9_-]+");
    private static final Pattern SC3_KEY_PATTERN = Pattern.compile("sctp([0-9]+)t[A-Za-z0-9_-]+", Pattern.CASE_INSENSITIVE);

    @Override
    public String channelType() {
        return NotificationModels.TYPE_SERVERCHAN;
    }

    @Override
    public String displayName() {
        return "Server酱 微信推送";
    }

    @Override
    public Set<String> secretFieldNames() {
        return Set.of("sendKey");
    }

    @Override
    public String validateConfig(Map<String, Object> config) {
        String sendKey = str(config, "sendKey");
        if (sendKey.isEmpty()) {
            return "请填写 Server酱 SendKey（SCT... 或 sctp...）";
        }
        if (!TURBO_KEY_PATTERN.matcher(sendKey).matches() && !SC3_KEY_PATTERN.matcher(sendKey).matches()) {
            return "请从 Server酱复制以 SCT 或 sctp 开头的 SendKey，仅填写密钥本身";
        }
        return null;
    }

    @Override
    public SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode) {
        String err = validateConfig(config);
        if (err != null) return SendResult.fail(err);
        String sendKey = str(config, "sendKey");
        try {
            String url = resolveEndpoint(sendKey);
            String payload = buildPayload(message, stealthMode);
            HttpResponseData resp = postJson(url, payload, null);
            return checkJsonAcknowledgment("Server酱", resp, 0, "code");
        } catch (Exception e) {
            return sendFailure("Server酱", e);
        }
    }

    public static String resolveEndpoint(String sendKey) {
        String key = sendKey.trim();
        Matcher m = SC3_KEY_PATTERN.matcher(key);
        if (m.matches()) {
            return "https://" + m.group(1) + ".push.ft07.com/send/" + key + ".send";
        }
        return "https://sctapi.ftqq.com/" + key + ".send";
    }

    public static String buildPayload(NotificationMessage message, boolean stealthMode) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", truncateChars(message.effectiveTitle(stealthMode), 120));
        body.put("desp", truncateChars(message.effectiveMarkdown(stealthMode), 16000));
        return MAPPER.writeValueAsString(body);
    }
}
