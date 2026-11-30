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
 * Bark 手机轻推送通道（iOS 零门槛推送，支持官方 api.day.app 与自建 Bark 服务器）。
 */
@Component
public class BarkChannelSender implements NotificationChannelSender {

    public static final String DEFAULT_SERVER = "https://api.day.app";

    @Override
    public String channelType() {
        return NotificationModels.TYPE_BARK;
    }

    @Override
    public String displayName() {
        return "Bark 手机推送 (iOS)";
    }

    @Override
    public Set<String> secretFieldNames() {
        return Set.of("deviceKey", "pushUrl");
    }

    @Override
    public String validateConfig(Map<String, Object> config) {
        String pushUrl = str(config, "pushUrl");
        String deviceKey = str(config, "deviceKey");
        if (!pushUrl.isEmpty()) {
            String error = validateHttpUrl(pushUrl, "Bark 推送地址");
            if (error != null) return error;
            return resolveEndpoint(config).deviceKey().isEmpty() ? "请填写 Bark Device Key" : null;
        }
        if (deviceKey.isEmpty()) {
            return "请填写 Bark Device Key 或完整推送地址（如 https://api.day.app/你的Key）";
        }
        String serverUrl = str(config, "serverUrl");
        if (!serverUrl.isEmpty()) {
            return validateHttpUrl(serverUrl, "Bark 服务器地址");
        }
        return null;
    }

    @Override
    public SendResult send(Map<String, Object> config, NotificationMessage message, boolean stealthMode) {
        String err = validateConfig(config);
        if (err != null) return SendResult.fail(err);
        try {
            EndpointAndKey endpoint = resolveEndpoint(config);
            String payload = buildPayload(config, endpoint.deviceKey(), message, stealthMode);
            HttpResponseData resp = postJson(endpoint.url(), payload, null);
            return checkJsonAcknowledgment("Bark", resp, 200, "code");
        } catch (Exception e) {
            return sendFailure("Bark", e);
        }
    }

    public record EndpointAndKey(String url, String deviceKey) {}

    public static EndpointAndKey resolveEndpoint(Map<String, Object> config) {
        String pushUrl = str(config, "pushUrl");
        if (!pushUrl.isEmpty()) {
            String trimmed = pushUrl.replaceAll("/+$", "");
            int idx = trimmed.lastIndexOf('/');
            if (idx > "https://".length()) {
                String maybeKey = trimmed.substring(idx + 1);
                String base = trimmed.substring(0, idx);
                if (!maybeKey.equalsIgnoreCase("push")) {
                    return new EndpointAndKey(base + "/push", maybeKey);
                }
                return new EndpointAndKey(trimmed, str(config, "deviceKey"));
            }
            return new EndpointAndKey(trimmed + "/push", str(config, "deviceKey"));
        }
        String server = str(config, "serverUrl");
        if (server.isEmpty()) server = DEFAULT_SERVER;
        server = server.replaceAll("/+$", "");
        return new EndpointAndKey(server + "/push", str(config, "deviceKey"));
    }

    public static String buildPayload(Map<String, Object> config, String deviceKey, NotificationMessage message, boolean stealthMode) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (deviceKey != null && !deviceKey.isBlank()) {
            body.put("device_key", deviceKey.trim());
        }
        body.put("title", message.effectiveTitle(stealthMode));
        body.put("body", truncateChars(message.effectivePlainText(stealthMode), 1600));
        String group = str(config, "group");
        if (group.isEmpty()) {
            group = stealthMode ? "ZeQi" : (message.getGroupTag() != null && !message.getGroupTag().isBlank() ? message.getGroupTag() : "择栖求职");
        }
        body.put("group", group);
        String sound = str(config, "sound");
        if (!sound.isEmpty()) {
            body.put("sound", sound);
        }
        if (!stealthMode && message.getLinkUrl() != null && !message.getLinkUrl().isBlank()) {
            body.put("url", message.getLinkUrl());
        }
        return MAPPER.writeValueAsString(body);
    }
}
