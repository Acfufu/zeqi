package com.zeqi.worker.utils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * M2（Issue #3）：商业 4 平台「岗位池水位闸」滞回状态机。
 * <p>
 * 规则：
 * 1. limit <= 0 表示关闭水位闸，永不暂停定时发现扫描；
 * 2. 未暂停时 pendingCount >= limit -> 触发暂停；
 * 3. 已暂停时仅当 pendingCount <= resumeLimit 时自动恢复（滞回防抖，区间 (resumeLimit, limit) 内保持暂停）；
 * 4. 仅影响 SCHEDULED 定时发现扫描，绝不拦截手动扫描、沟通同步或免风控央国企平台。
 */
public final class PendingQueueWaterlineGuard {

    public record Decision(
            boolean shouldPause,
            boolean resumedNow,
            Integer pendingCount,
            int limit,
            int resumeLimit,
            String message
    ) {}

    private volatile boolean paused = false;
    private Integer lastPendingCount;
    private int lastLimit = CollectionLimitPolicy.DEFAULT_PENDING_QUEUE_LIMIT;
    private int lastResumeLimit = CollectionLimitPolicy.DEFAULT_PENDING_QUEUE_RESUME_LIMIT;

    public synchronized Decision evaluate(Integer rawPendingCount, Integer rawLimit, Integer rawResumeLimit) {
        Integer pending = rawPendingCount != null ? Math.max(0, rawPendingCount) : null;
        int limit = CollectionLimitPolicy.clampPendingQueueLimit(rawLimit);
        int resumeLimit = CollectionLimitPolicy.clampPendingQueueResumeLimit(rawResumeLimit, limit);
        if (pending != null) this.lastPendingCount = pending;
        this.lastLimit = limit;
        this.lastResumeLimit = resumeLimit;

        if (limit <= 0) {
            boolean wasPaused = this.paused;
            this.paused = false;
            return new Decision(false, wasPaused, pending, 0, 0, null);
        }

        if (pending == null) {
            return new Decision(paused, false, lastPendingCount, limit, resumeLimit,
                    paused ? "暂时无法更新待处理岗位数，定时发现扫描继续暂停" : null);
        }

        if (!this.paused) {
            if (pending >= limit) {
                this.paused = true;
                return new Decision(true, false, pending, limit, resumeLimit, buildPauseMessage(pending, limit, resumeLimit));
            }
            return new Decision(false, false, pending, limit, resumeLimit, null);
        }

        if (pending <= resumeLimit) {
            this.paused = false;
            return new Decision(false, true, pending, limit, resumeLimit,
                    String.format("待处理岗位已降至 %d 个（恢复水位 %d），定时发现扫描已自动恢复", pending, resumeLimit));
        }

        return new Decision(true, false, pending, limit, resumeLimit, buildPauseMessage(pending, limit, resumeLimit));
    }

    public boolean isPaused() {
        return paused;
    }

    public synchronized void clearIfDisabled(Integer rawLimit) {
        if (CollectionLimitPolicy.clampPendingQueueLimit(rawLimit) <= 0) {
            this.paused = false;
        }
    }

    public synchronized Map<String, Object> snapshotFields(
            Integer cachedCount, Integer rawLimit, Integer rawResumeLimit, boolean monitorEnabled
    ) {
        lastLimit = CollectionLimitPolicy.clampPendingQueueLimit(rawLimit);
        lastResumeLimit = CollectionLimitPolicy.clampPendingQueueResumeLimit(rawResumeLimit, lastLimit);
        if (lastLimit <= 0) paused = false;
        return cachedSnapshotFields(cachedCount, monitorEnabled);
    }

    public synchronized Map<String, Object> cachedSnapshotFields(Integer cachedCount, boolean monitorEnabled) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pausedByWaterline", monitorEnabled && lastLimit > 0 && paused);
        fields.put("pendingQueueCount", cachedCount != null ? cachedCount : lastPendingCount);
        fields.put("waterlineLimit", lastLimit);
        fields.put("waterlineResumeAt", lastResumeLimit);
        return fields;
    }

    public static String buildPauseMessage(int pending, int limit, int resumeLimit) {
        return String.format("待处理岗位已达 %d 个（阈值 %d），已自动暂停定时发现扫描，清理至 %d 个或更少后自动恢复",
                pending, limit, resumeLimit);
    }
}
