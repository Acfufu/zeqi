package com.zeqi.worker.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.notification.channel.HttpNotificationSupport;
import com.zeqi.application.notification.dto.NotificationModels;
import com.zeqi.application.notification.dto.NotificationModels.NotificationMessage;
import com.zeqi.application.notification.service.NotificationDispatchService;
import com.zeqi.application.notification.service.NotificationRhythmService;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.service.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 */
@Slf4j
@Service
public class Bot {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static volatile Bot INSTANCE;

    private final ConfigService configService;
    @Autowired(required = false)
    private ObjectProvider<NotificationDispatchService> dispatchServiceProvider;
    @Autowired(required = false)
    private ObjectProvider<NotificationRhythmService> rhythmServiceProvider;
    private volatile String hookUrl;
    private volatile boolean isSend;

    public record PushResult(boolean success, String message) {}

    @Autowired
    public Bot(ConfigService configService) {
        this.configService = configService;
        INSTANCE = this;
        reloadConfig();
    }

    /**
     * 从数据库配置表加载所需配置
     */
    public void reloadConfig() {
        try {
            this.hookUrl = configService.getConfigValue("HOOK_URL");
            String sendFlag = configService.getConfigValue("BOT_IS_SEND");
            this.isSend = ("true".equalsIgnoreCase(sendFlag) || "1".equals(sendFlag));

            if (this.hookUrl == null || this.hookUrl.isBlank()) {
                log.warn("HOOK_URL 未配置，Bot 将不发送消息。");
                this.isSend = false;
            }
        } catch (Exception e) {
            log.error("加载Bot配置失败: {}", e.getMessage());
            this.isSend = false;
        }
    }

    public static void sendMessageByTime(String message) {
        Bot inst = INSTANCE;
        if (inst == null) {
            log.error("Bot 尚未初始化为 Spring Bean，忽略发送。");
            return;
        }
        inst.sendMessageByTimeInstance(message);
    }

    public void sendMessageByTimeInstance(String message) {
        String currentTime = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        String formattedMessage = String.format("%s %s", currentTime, message);
        sendMessageInstance(formattedMessage);
    }

    public static void sendMessage(String message) {
        Bot inst = INSTANCE;
        if (inst == null) {
            log.warn("Bot 尚未初始化为 Spring Bean，忽略发送。");
            return;
        }
        inst.sendMessageInstance(message);
    }

    public static void sendMarkdownMessage(String markdown) {
        Bot inst = INSTANCE;
        if (inst == null) {
            log.warn("Bot 尚未初始化为 Spring Bean，忽略发送 Markdown。");
            return;
        }
        inst.sendMarkdownInstance(markdown);
    }

    public static void sendBossSecurityAlert(String detail) {
        Bot inst = INSTANCE;
        if (inst == null) return;
        try {
            NotificationDispatchService dispatch = inst.getDispatchService();
            if (dispatch != null && dispatch.managesLegacyWeCom()) {
                NotificationRhythmService rhythm = inst.rhythmServiceProvider != null
                        ? inst.rhythmServiceProvider.getIfAvailable() : null;
                if (rhythm != null) {
                    rhythm.onPlatformAlertAsync(ScoringModels.PLATFORM_BOSS, NotificationModels.EVENT_SECURITY_VERIFY, detail);
                }
                return;
            }
            inst.sendMarkdownInstance("## BOSS直聘触发安全验证\n> " + detail);
        } catch (Exception e) {
            log.warn("无法发送 Boss 安全验证提醒: {}", e.getClass().getSimpleName());
        }
    }

    private NotificationDispatchService getDispatchService() {
        return dispatchServiceProvider != null ? dispatchServiceProvider.getIfAvailable() : null;
    }

    public void sendMessageInstance(String message) {
        NotificationDispatchService dispatch = getDispatchService();
        if (dispatch != null && dispatch.managesLegacyWeCom()) {
            dispatch.dispatch(NotificationMessage.builder()
                    .eventType(NotificationModels.EVENT_LEGACY_BOT)
                    .eventScope(NotificationModels.SCOPE_SYSTEM_ALERT)
                    .title("择栖运行通知")
                    .stealthTitle("ZeQi 状态通知")
                    .markdown(message)
                    .plainText(message)
                    .stealthMarkdown("ZeQi 有 1 条新的运行状态通知，请打开本机查看。")
                    .build());
            return;
        }
        if (!isSend) {
            return;
        }
        String targetUrl = this.hookUrl;
        if (targetUrl == null || targetUrl.isBlank()) {
            log.warn("HOOK_URL 未设置，无法推送消息。");
            return;
        }
        PushResult result = postWebhook(targetUrl, buildTextPayload(message));
        if (!result.success()) {
            log.error("消息推送失败: {}", result.message());
        }
    }

    public void sendMarkdownInstance(String markdown) {
        NotificationDispatchService dispatch = getDispatchService();
        if (dispatch != null && dispatch.managesLegacyWeCom()) {
            String firstLine = markdown == null ? "择栖通知" : markdown.lines().findFirst().orElse("择栖通知")
                    .replaceAll("^#+\\s*", "").trim();
            dispatch.dispatch(NotificationMessage.builder()
                    .eventType(NotificationModels.EVENT_LEGACY_BOT)
                    .eventScope(NotificationModels.SCOPE_SYSTEM_ALERT)
                    .title(firstLine.isEmpty() ? "择栖通知" : firstLine)
                    .stealthTitle("ZeQi 状态提醒")
                    .markdown(markdown)
                    .stealthMarkdown("ZeQi 有 1 条新的运行提醒，请打开本机查看。")
                    .build());
            return;
        }
        if (!isSend) {
            return;
        }
        String targetUrl = this.hookUrl;
        if (targetUrl == null || targetUrl.isBlank()) {
            log.warn("HOOK_URL 未设置，无法推送 Markdown 消息。");
            return;
        }
        PushResult result = postWebhook(targetUrl, buildMarkdownPayload(markdown));
        if (!result.success()) {
            log.error("Markdown 消息推送失败: {}", result.message());
        }
    }

    /**
     * 发送测试消息（忽略 BOT_IS_SEND 开关，便于用户配置时立即验证 Webhook 可达性）
     */
    public PushResult sendTestMessage(String overrideHookUrl) {
        String targetUrl = overrideHookUrl;
        if (targetUrl == null || targetUrl.isBlank()) {
            NotificationDispatchService dispatch = getDispatchService();
            if (dispatch != null && dispatch.managesLegacyWeCom()) {
                return new PushResult(false, "请在消息推送页选择要测试的通道");
            }
            reloadConfig();
            targetUrl = this.hookUrl;
        }
        if (targetUrl == null || targetUrl.isBlank()) {
            return new PushResult(false, "Webhook URL 为空，请先填写企业微信机器人地址");
        }
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        String markdown = "## 🍀 Get Jobs 推送测试成功\n"
                + "> 时间：" + now + "\n"
                + "> 说明：后续监控发现新岗位、登录态掉线或触发滑块校验时将通过此通道提醒你。";
        return postWebhook(targetUrl, buildMarkdownPayload(markdown));
    }

    /**
     * 构造企业微信 text 类型 JSON 载荷（安全转义换行、引号等特殊字符）
     */
    public static String buildTextPayload(String content) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("msgtype", "text");
            body.put("text", Map.of("content", content == null ? "" : content));
            return OBJECT_MAPPER.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException("序列化企微 text 载荷失败", e);
        }
    }

    /**
     * 构造企业微信 markdown 类型 JSON 载荷（超长时自动截断到企业微信 4096 字节安全范围内）
     */
    public static String buildMarkdownPayload(String markdown) {
        try {
            String safeContent = truncateUtf8(markdown == null ? "" : markdown, 3900);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("msgtype", "markdown");
            body.put("markdown", Map.of("content", safeContent));
            return OBJECT_MAPPER.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException("序列化企微 markdown 载荷失败", e);
        }
    }

    static String truncateUtf8(String text, int maxBytes) {
        if (text == null) return "";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) return text;
        String suffix = "\n> ...(内容较长已截断，请在管理后台查看全部)";
        int limit = Math.max(0, maxBytes - suffix.getBytes(StandardCharsets.UTF_8).length);
        StringBuilder sb = new StringBuilder();
        int used = 0;
        for (int i = 0; i < text.length(); i++) {
            String ch = text.substring(i, i + 1);
            int len = ch.getBytes(StandardCharsets.UTF_8).length;
            if (used + len > limit) break;
            sb.append(ch);
            used += len;
        }
        return sb.append(suffix).toString();
    }

    private PushResult postWebhook(String targetUrl, String payloadJson) {
        try {
            var response = HttpNotificationSupport.postJson(targetUrl, payloadJson, null);
            var result = HttpNotificationSupport.checkJsonAcknowledgment("企业微信", response, 0, "errcode");
            return new PushResult(result.success(), result.message());
        } catch (Exception e) {
            return new PushResult(false, HttpNotificationSupport.sendFailure("企业微信", e).message());
        }
    }

    public static void main(String[] args) {
        // 本地测试请确保 Spring 容器已初始化并注入 ConfigService。
    }
}
