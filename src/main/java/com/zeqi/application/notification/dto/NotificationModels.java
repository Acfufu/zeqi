package com.zeqi.application.notification.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.*;

/**
 * M2-B 个人级多通道推送与双节奏策略数据模型。
 */
public final class NotificationModels {

    private NotificationModels() {}

    // ========== 通道类型（4 大类 · 8 种） ==========
    public static final String TYPE_EMAIL_SMTP = "EMAIL_SMTP";
    public static final String TYPE_BARK = "BARK";
    public static final String TYPE_PUSHPLUS = "PUSHPLUS";
    public static final String TYPE_SERVERCHAN = "SERVERCHAN";
    public static final String TYPE_WECOM = "WECOM";
    public static final String TYPE_FEISHU = "FEISHU";
    public static final String TYPE_DINGTALK = "DINGTALK";
    public static final String TYPE_WEBHOOK = "WEBHOOK";

    public static final List<String> ALL_CHANNEL_TYPES = List.of(
            TYPE_EMAIL_SMTP, TYPE_BARK, TYPE_PUSHPLUS, TYPE_SERVERCHAN,
            TYPE_WECOM, TYPE_FEISHU, TYPE_DINGTALK, TYPE_WEBHOOK
    );

    // ========== 订阅事件域 ==========
    public static final String SCOPE_INSTANT_HIGH_SCORE = "INSTANT_HIGH_SCORE";
    public static final String SCOPE_DAILY_DIGEST = "DAILY_DIGEST";
    public static final String SCOPE_SYSTEM_ALERT = "SYSTEM_ALERT";

    public static final List<String> ALL_SCOPES = List.of(
            SCOPE_INSTANT_HIGH_SCORE, SCOPE_DAILY_DIGEST, SCOPE_SYSTEM_ALERT
    );

    // ========== 通道隐私脱敏模式 ==========
    public static final String PRIVACY_FULL = "FULL";
    public static final String PRIVACY_STEALTH = "STEALTH";

    // ========== 日志事件类型 ==========
    public static final String EVENT_HIGH_SCORE_JOB = "HIGH_SCORE_JOB";
    public static final String EVENT_AI_UPGRADE_JOB = "AI_UPGRADE_JOB";
    public static final String EVENT_SOE_DEADLINE = "SOE_DEADLINE";
    public static final String EVENT_DAILY_DIGEST = "DAILY_DIGEST";
    public static final String EVENT_LOGIN_EXPIRED = "LOGIN_EXPIRED";
    public static final String EVENT_SECURITY_VERIFY = "SECURITY_VERIFY";
    public static final String EVENT_LEGACY_BOT = "LEGACY_BOT";
    public static final String EVENT_TEST = "TEST";
    public static final String EVENT_JOB_DEDUP = "JOB_DEDUP";
    public static final String CFG_LEGACY_WECOM_MIGRATED = "NOTIFY_LEGACY_WECOM_MIGRATED";

    // ========== 投递状态 ==========
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_SKIPPED = "SKIPPED";

    // ========== 配置键 ==========
    public static final String CFG_POLICY_JSON = "NOTIFY_POLICY_JSON";

    public static String normalizeChannelType(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toUpperCase(Locale.ROOT);
        return switch (t) {
            case "EMAIL", "SMTP", "EMAIL_SMTP" -> TYPE_EMAIL_SMTP;
            case "WECOM", "WECHAT_WORK", "WXWORK" -> TYPE_WECOM;
            case "FEISHU", "LARK" -> TYPE_FEISHU;
            case "DINGTALK", "DINGDING" -> TYPE_DINGTALK;
            case "BARK" -> TYPE_BARK;
            case "PUSHPLUS" -> TYPE_PUSHPLUS;
            case "SERVERCHAN", "FTQQ", "SC3" -> TYPE_SERVERCHAN;
            case "WEBHOOK", "GENERIC_WEBHOOK", "CUSTOM_WEBHOOK" -> TYPE_WEBHOOK;
            default -> t;
        };
    }

    public static String channelTypeLabel(String raw) {
        return switch (normalizeChannelType(raw)) {
            case TYPE_EMAIL_SMTP -> "个人邮箱 (SMTP)";
            case TYPE_BARK -> "Bark 手机推送 (iOS)";
            case TYPE_PUSHPLUS -> "PushPlus 微信推送";
            case TYPE_SERVERCHAN -> "Server酱 微信推送";
            case TYPE_WECOM -> "企业微信机器人";
            case TYPE_FEISHU -> "飞书机器人";
            case TYPE_DINGTALK -> "钉钉机器人";
            case TYPE_WEBHOOK -> "通用 JSON Webhook";
            default -> raw != null ? raw : "未知通道";
        };
    }

    public static String normalizePrivacyMode(String raw) {
        if (raw != null && PRIVACY_STEALTH.equalsIgnoreCase(raw.trim())) {
            return PRIVACY_STEALTH;
        }
        return PRIVACY_FULL;
    }

    public static List<String> normalizeScopes(Collection<String> raw) {
        if (raw == null) {
            return new ArrayList<>(ALL_SCOPES);
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String s : raw) {
            if (s == null) continue;
            String up = s.trim().toUpperCase(Locale.ROOT);
            if (ALL_SCOPES.contains(up)) {
                set.add(up);
            }
        }
        return new ArrayList<>(set);
    }

    public record SendResult(boolean success, String message) {
        public static SendResult ok(String message) {
            return new SendResult(true, message != null ? message : "发送成功");
        }

        public static SendResult fail(String message) {
            return new SendResult(false, message != null && !message.isBlank() ? message : "发送失败");
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NotificationMessage {
        private String eventType;
        private String eventScope;
        private String dedupKey;
        private String title;
        private String stealthTitle;
        private String markdown;
        private String stealthMarkdown;
        private String plainText;
        private String stealthPlainText;
        private String html;
        private String stealthHtml;
        private String linkUrl;
        private String groupTag;

        public String effectiveTitle(boolean stealth) {
            if (stealth) return stealthTitle != null && !stealthTitle.isBlank() ? stealthTitle : "ZeQi 通知提醒";
            return title != null ? title : "择栖消息提醒";
        }

        public String effectiveMarkdown(boolean stealth) {
            String md = stealth ? stealthMarkdown : markdown;
            if (md != null && !md.isBlank()) return md;
            String text = stealth ? stealthPlainText : plainText;
            return text != null ? text : "";
        }

        public String effectivePlainText(boolean stealth) {
            String text = stealth ? stealthPlainText : plainText;
            if (text != null && !text.isBlank()) return text;
            return stripMarkdownLight(stealth ? stealthMarkdown : markdown);
        }

        public String effectiveHtml(boolean stealth) {
            String body = stealth ? stealthHtml : html;
            return body != null && !body.isBlank() ? body : null;
        }
    }

    public static String stripMarkdownLight(String md) {
        if (md == null) return "";
        return md.replaceAll("\\[([^\\]]+)\\]\\(([^)]+)\\)", "$1")
                .replaceAll("(?m)^#{1,6}\\s*", "")
                .replaceAll("(?m)^>\\s*", "")
                .replace("**", "")
                .replace("`", "")
                .trim();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NotificationChannelDto {
        private Long id;
        private String name;
        private String channelType;
        private String channelTypeLabel;
        private boolean enabled;
        private Map<String, Object> config;
        private Map<String, Boolean> secretFieldsPresent;
        private List<String> eventScopes;
        private String privacyMode;
        private String lastTestStatus;
        private String lastTestMessage;
        private String lastTestAt;
        private String createdAt;
        private String updatedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChannelUpsertRequest {
        private String name;
        private String channelType;
        private Boolean enabled;
        private Map<String, Object> config;
        private List<String> eventScopes;
        private String privacyMode;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChannelTestRequest {
        private Long channelId;
        private String name;
        private String channelType;
        private Map<String, Object> config;
        private String privacyMode;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NotificationPolicyDto {
        private Long revision;

        @Builder.Default
        private boolean enabled = true;

        // 节奏 1：高分即时推送
        @Builder.Default
        private boolean instantEnabled = true;
        /** S | A | CUSTOM */
        @Builder.Default
        private String instantMinGrade = "S";
        @Builder.Default
        private double instantMinScore = 80.0;
        @Builder.Default
        private boolean instantExcludeVeto = true;
        @Builder.Default
        private boolean instantIncludeAiUpgrade = true;
        @Builder.Default
        private int instantMaxPerScan = 8;
        @Builder.Default
        private int instantDailyMaxBatches = 5;

        // 异常告警（登录过期 / 安全验证）
        @Builder.Default
        private boolean alertEnabled = true;
        @Builder.Default
        private int alertCooldownMinutes = 60;

        // 免打扰时段
        @Builder.Default
        private boolean quietHoursEnabled = true;
        @Builder.Default
        private String quietHoursStart = "22:30";
        @Builder.Default
        private String quietHoursEnd = "08:30";

        // 节奏 2：每日定时简报
        @Builder.Default
        private boolean digestEnabled = true;
        @Builder.Default
        private List<String> digestTimes = new ArrayList<>(List.of("18:00"));
        @Builder.Default
        private int digestTopN = 8;
        @Builder.Default
        private boolean digestSkipWhenEmpty = true;

        // M1（Issue #6）：每日简报会话沉默与投后停滞提醒
        @Builder.Default
        private boolean digestIncludeCommReminders = true;
        @Builder.Default
        private int digestReplyOverdueDays = 2;
        @Builder.Default
        private int digestHrSilentDays = 3;
        @Builder.Default
        private boolean digestIncludeTrackerStale = true;
        @Builder.Default
        private int digestTrackerStaleDays = 5;

        public static NotificationPolicyDto defaults() {
            return NotificationPolicyDto.builder().build();
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DeliveryLogDto {
        private Long id;
        private String eventType;
        private String dedupKey;
        private Long channelId;
        private String channelName;
        private String channelType;
        private String title;
        private String summary;
        private String status;
        private String errorMessage;
        private String createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DispatchSummary {
        private int attemptedChannels;
        private int sentChannels;
        private int failedChannels;
        private boolean skipped;
        private String message;
        private List<ChannelSendOutcome> outcomes;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChannelSendOutcome {
        private Long channelId;
        private String channelName;
        private String channelType;
        private boolean success;
        private String message;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DigestPreviewDto {
        private String generatedAt;
        private String windowLabel;
        private boolean hasContent;
        private int newJobCount;
        private int highScoreCount;
        private int changeCount;
        private int unhealthyPlatformCount;
        private int replyOverdueCount;
        private int hrSilentCount;
        private int trackerStaleCount;
        private String title;
        private String markdown;
        private String html;
        private String stealthTitle;
        private String stealthMarkdown;
    }
}
