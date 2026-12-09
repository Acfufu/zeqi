package com.zeqi.worker.utils;

/**
 * 四平台统一的采集数量与详情风控上限策略（Single Source of Truth）。
 * <p>
 * 负责定义前后端一致的默认值、最小下限、温和黄标阈值、安全硬上限，以及
 * 「单轮详情上限 ≤ 每日详情总上限」联动裁剪与风控 24h 冷却减半规则。
 */
public final class CollectionLimitPolicy {

    private CollectionLimitPolicy() {}

    public static final String CFG_UNRESTRICTED_PLATFORM_LIMITS = "UNRESTRICTED_PLATFORM_LIMITS";
    public static final String CFG_UNRESTRICTED_PLATFORM_LIMITS_ACK_AT = "UNRESTRICTED_PLATFORM_LIMITS_ACK_AT";
    /** 解除上限模式下的防整型溢出边界（兼顾公平配额切分计算与“实质无上限”语义） */
    public static final int UNRESTRICTED_MAX_VALUE = 100_000;

    private static volatile boolean unrestrictedPlatformLimitsEnabled = false;

    public static boolean isUnrestrictedPlatformLimitsEnabled() {
        return unrestrictedPlatformLimitsEnabled;
    }

    public static void setUnrestrictedPlatformLimitsEnabled(boolean enabled) {
        unrestrictedPlatformLimitsEnabled = enabled;
    }

    public static int effectiveMaxMonitorScan() {
        return unrestrictedPlatformLimitsEnabled ? UNRESTRICTED_MAX_VALUE : MAX_MONITOR_MAX_SCAN;
    }

    public static int effectiveMaxFullScan() {
        return unrestrictedPlatformLimitsEnabled ? UNRESTRICTED_MAX_VALUE : MAX_FULL_MAX_SCAN;
    }

    public static int effectiveMaxMonitorDetailClickLimit() {
        return unrestrictedPlatformLimitsEnabled ? UNRESTRICTED_MAX_VALUE : MAX_MONITOR_DETAIL_CLICK_LIMIT;
    }

    public static int effectiveMaxFullDetailClickLimit() {
        return unrestrictedPlatformLimitsEnabled ? UNRESTRICTED_MAX_VALUE : MAX_FULL_DETAIL_CLICK_LIMIT;
    }

    public static int effectiveMaxDailyDetailLimit() {
        return unrestrictedPlatformLimitsEnabled ? UNRESTRICTED_MAX_VALUE : MAX_DAILY_DETAIL_LIMIT;
    }

    public static int effectiveMaxDailyDeliverLimit() {
        return unrestrictedPlatformLimitsEnabled ? UNRESTRICTED_MAX_VALUE : MAX_DAILY_DELIVER_LIMIT;
    }

    public static int effectiveMaxManualBatchDeliverLimit() {
        return unrestrictedPlatformLimitsEnabled ? UNRESTRICTED_MAX_VALUE : MAX_MANUAL_BATCH_DELIVER_LIMIT;
    }

    public static int effectiveMax(int safeMax) {
        return unrestrictedPlatformLimitsEnabled ? UNRESTRICTED_MAX_VALUE : safeMax;
    }

    // ==================== 每词扫描数量上限 ====================
    public static final int MIN_MONITOR_MAX_SCAN = 5;
    public static final int DEFAULT_MONITOR_MAX_SCAN = 40;
    public static final int SOFT_WARN_MONITOR_MAX_SCAN = 100;
    public static final int MAX_MONITOR_MAX_SCAN = 150;

    public static final int MIN_FULL_MAX_SCAN = 20;
    public static final int DEFAULT_FULL_MAX_SCAN = 120;
    public static final int SOFT_WARN_FULL_MAX_SCAN = 200;
    public static final int MAX_FULL_MAX_SCAN = 300;

    // ==================== 详情抓取点击上限（单轮 & 每日共享桶） ====================
    // 首卡默认展开，重新取得详情需要切走一次再切回。
    public static final int MIN_DETAIL_CLICK_BOSS = 2;
    public static final int MIN_DETAIL_CLICK_OTHER = 0;

    public static final int DEFAULT_MONITOR_DETAIL_CLICK_LIMIT = 25;
    public static final int SOFT_WARN_MONITOR_DETAIL_CLICK_LIMIT = 40;
    public static final int MAX_MONITOR_DETAIL_CLICK_LIMIT = 50;

    public static final int DEFAULT_FULL_DETAIL_CLICK_LIMIT = 60;
    public static final int SOFT_WARN_FULL_DETAIL_CLICK_LIMIT = 100;
    public static final int MAX_FULL_DETAIL_CLICK_LIMIT = 150;

    public static final int DEFAULT_DAILY_DETAIL_LIMIT = 150;
    public static final int SOFT_WARN_DAILY_DETAIL_LIMIT = 250;
    public static final int MAX_DAILY_DETAIL_LIMIT = 300;

    // ==================== 冷却、排期与自动外发上限 ====================
    public static final int MIN_DETAIL_COOLDOWN_HOURS = 1;
    public static final int DEFAULT_DETAIL_COOLDOWN_HOURS = 24;
    public static final int MAX_DETAIL_COOLDOWN_HOURS = 168;

    public static final int MIN_MONITOR_INTERVAL_MINUTES = 10;
    public static final int DEFAULT_MONITOR_INTERVAL_MINUTES = 30;
    public static final int MAX_MONITOR_INTERVAL_MINUTES = 360;

    public static final int MIN_DAILY_DELIVER_LIMIT = 1;
    public static final int DEFAULT_DAILY_DELIVER_LIMIT = 30;
    public static final int SOFT_WARN_DAILY_DELIVER_LIMIT = 60;
    public static final int MAX_DAILY_DELIVER_LIMIT = 100;

    // ==================== 手动勾选小批量确认投递上限（商业 4 平台，默认 10 / 温和提示 >15 / 硬上限 30） ====================
    public static final int MIN_MANUAL_BATCH_DELIVER_LIMIT = 1;
    public static final int DEFAULT_MANUAL_BATCH_DELIVER_LIMIT = 10;
    public static final int SOFT_WARN_MANUAL_BATCH_DELIVER_LIMIT = 15;
    public static final int MAX_MANUAL_BATCH_DELIVER_LIMIT = 30;

    // ==================== 岗位池水位闸（Issue #3 · 商业 4 平台默认 120 停 / 90 复） ====================
    public static final int DEFAULT_PENDING_QUEUE_LIMIT = 120;
    public static final int MIN_PENDING_QUEUE_LIMIT = 20;
    public static final int MAX_PENDING_QUEUE_LIMIT = 500;
    public static final int DEFAULT_PENDING_QUEUE_RESUME_LIMIT = 90;
    public static final int MIN_PENDING_QUEUE_RESUME_LIMIT = 10;

    // ==================== 深度模式防风控保护 ====================
    public static final boolean DEFAULT_FULL_REFRESH_EXISTING = false;
    /** 深度建库模式单轮累计触发安全验证达此次数时立即熔断暂停，避免账号持续撞风控 */
    public static final int FULL_MODE_VERIFY_CIRCUIT_BREAKER_THRESHOLD = 2;
    /** 风控触发后的单轮降速冷却时长（小时） */
    public static final int RISK_COOLDOWN_HOURS = 24;

    // ==================== 3 档一键预设（与前端 front/lib/collection-limits.ts 严格对齐） ====================
    public record Preset(
            String key,
            int monitorMaxScan,
            int fullMaxScan,
            int monitorDetailClickLimit,
            int fullDetailClickLimit,
            int dailyDetailLimit
    ) {}

    public static final Preset PRESET_CONSERVATIVE = new Preset("CONSERVATIVE", 30, 80, 15, 40, 100);
    public static final Preset PRESET_BALANCED = new Preset("BALANCED", 40, 120, 25, 60, 150);
    public static final Preset PRESET_DEEP_BUILD = new Preset("DEEP_BUILD", 60, 180, 40, 90, 240);

    public static int clampMonitorMaxScan(Integer raw) {
        if (raw == null) return DEFAULT_MONITOR_MAX_SCAN;
        return clamp(raw, MIN_MONITOR_MAX_SCAN, effectiveMaxMonitorScan());
    }

    public static int clampFullMaxScan(Integer raw) {
        if (raw == null) return DEFAULT_FULL_MAX_SCAN;
        return clamp(raw, MIN_FULL_MAX_SCAN, effectiveMaxFullScan());
    }

    public static int clampDailyDetailLimit(Integer raw, boolean allowZero) {
        int min = allowZero ? MIN_DETAIL_CLICK_OTHER : MIN_DETAIL_CLICK_BOSS;
        if (raw == null) return DEFAULT_DAILY_DETAIL_LIMIT;
        return clamp(raw, min, effectiveMaxDailyDetailLimit());
    }

    public static int clampMonitorDetailClickLimit(Integer raw, boolean allowZero, int effectiveDailyLimit) {
        int min = allowZero ? MIN_DETAIL_CLICK_OTHER : MIN_DETAIL_CLICK_BOSS;
        int base = raw == null
                ? DEFAULT_MONITOR_DETAIL_CLICK_LIMIT
                : clamp(raw, min, effectiveMaxMonitorDetailClickLimit());
        return capByDailyLimit(base, effectiveDailyLimit, allowZero);
    }

    public static int clampFullDetailClickLimit(Integer raw, boolean allowZero, int effectiveDailyLimit) {
        int min = allowZero ? MIN_DETAIL_CLICK_OTHER : MIN_DETAIL_CLICK_BOSS;
        int base = raw == null
                ? DEFAULT_FULL_DETAIL_CLICK_LIMIT
                : clamp(raw, min, effectiveMaxFullDetailClickLimit());
        return capByDailyLimit(base, effectiveDailyLimit, allowZero);
    }

    public static int clampDetailCooldownHours(Integer raw) {
        if (raw == null) return DEFAULT_DETAIL_COOLDOWN_HOURS;
        return clamp(raw, MIN_DETAIL_COOLDOWN_HOURS, MAX_DETAIL_COOLDOWN_HOURS);
    }

    public static int clampMonitorIntervalMinutes(Integer raw) {
        if (raw == null) return DEFAULT_MONITOR_INTERVAL_MINUTES;
        return clamp(raw, MIN_MONITOR_INTERVAL_MINUTES, MAX_MONITOR_INTERVAL_MINUTES);
    }

    public static int clampDailyDeliverLimit(Integer raw) {
        if (raw == null) return DEFAULT_DAILY_DELIVER_LIMIT;
        return clamp(raw, MIN_DAILY_DELIVER_LIMIT, effectiveMaxDailyDeliverLimit());
    }

    /**
     * 裁剪单次手动勾选批量确认投递上限：默认保护范围 [1, 30]，解除安全上限后允许自定义更高值。
     */
    public static int clampManualBatchDeliverLimit(Integer raw) {
        if (raw == null) return DEFAULT_MANUAL_BATCH_DELIVER_LIMIT;
        return clamp(raw, MIN_MANUAL_BATCH_DELIVER_LIMIT, effectiveMaxManualBatchDeliverLimit());
    }

    /**
     * 裁剪待处理岗位池水位上限：0 表示关闭，开启时允许任意 >= 20 的正整数（默认 120，纯本地不设硬顶）。
     */
    public static int clampPendingQueueLimit(Integer raw) {
        if (raw == null) return DEFAULT_PENDING_QUEUE_LIMIT;
        if (raw <= 0) return 0;
        return clamp(raw, MIN_PENDING_QUEUE_LIMIT, UNRESTRICTED_MAX_VALUE);
    }

    /**
     * 裁剪待处理岗位池恢复水位（滞回下限）：关闭时返回 0；开启时强制 < effectiveLimit 且 >= 10。
     */
    public static int clampPendingQueueResumeLimit(Integer raw, int effectiveLimit) {
        if (effectiveLimit <= 0) return 0;
        int maxResume = Math.max(1, effectiveLimit - 1);
        int minResume = Math.min(MIN_PENDING_QUEUE_RESUME_LIMIT, maxResume);
        int fallback = Math.max(minResume, Math.min(maxResume, (int) Math.floor(effectiveLimit * 0.75)));
        if (raw == null || raw <= 0) return fallback;
        return clamp(raw, minResume, maxResume);
    }

    public static int normalizeBooleanFlag(Integer raw) {
        return Integer.valueOf(1).equals(raw) ? 1 : 0;
    }

    /**
     * 计算单轮有效详情点击上限：风控触发后的 24h 冷却期内自动降速减半（且不高于用户配置值）。
     */
    public static int resolveEffectivePerRunDetailLimit(int configuredLimit, boolean inRiskCooldown) {
        int safeLimit = Math.max(0, configuredLimit);
        if (!inRiskCooldown) {
            return safeLimit;
        }
        return Math.min(safeLimit, Math.max(5, safeLimit / 2));
    }

    private static int capByDailyLimit(int perRun, int effectiveDailyLimit, boolean allowZero) {
        if (effectiveDailyLimit <= 0) {
            return allowZero ? 0 : Math.min(perRun, MIN_DETAIL_CLICK_BOSS);
        }
        return Math.min(perRun, effectiveDailyLimit);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
