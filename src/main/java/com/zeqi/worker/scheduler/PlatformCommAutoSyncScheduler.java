package com.zeqi.worker.scheduler;

import com.zeqi.application.scoring.dto.M3DecisionModels.CommAutoSyncConfigDto;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.PlatformCommSyncService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 「面试与 Offer」平台动态克制型自动只读拉取调度器（方案 2）：
 * 1. 扫岗顺风车：每次平台扫描无风控正常结束后，热态顺带静默拉取该平台最新进展（受最小间隔冷却约束）；
 * 2. 进页静默补拉：用户打开「面试与 Offer」页时，后台异步拉取当前已在线且超间隔未同步的平台；
 * 3. 低频后台定时：默认开启（60 分钟间隔）；仅在活跃时段内巡检「已在线」平台，绝不唤醒休眠待命平台，绝不与抓岗任务抢占浏览器。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PlatformCommAutoSyncScheduler {

    private static final long AFTER_SCAN_DELAY_SECONDS = 5L;

    private final PlatformCommSyncService commSyncService;

    @Autowired(required = false)
    private PlatformMonitorCoordinator monitorCoordinator;

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "offers-comm-auto-sync");
        t.setDaemon(true);
        return t;
    });
    private final ConcurrentHashMap<String, ScheduledFuture<?>> pendingAfterScan = new ConcurrentHashMap<>();
    private final AtomicBoolean autoTaskActive = new AtomicBoolean(false);

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * 扫岗顺风车入口：某平台完成一轮无风控岗位扫描后，延迟 5 秒静默顺带同步该平台最新沟通/投递进展。
     */
    public void notifyScanCompleted(String rawPlatform) {
        if (commSyncService == null || rawPlatform == null || rawPlatform.isBlank()) return;
        CommAutoSyncConfigDto cfg = commSyncService.loadAutoSyncConfig();
        if (!cfg.isSyncAfterScan()) return;
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        if (!PlatformCommSyncService.ALL_PLATFORMS.contains(platform)) return;

        ScheduledFuture<?> prev = pendingAfterScan.remove(platform);
        if (prev != null) prev.cancel(false);

        ScheduledFuture<?> task = executor.schedule(
                () -> {
                    pendingAfterScan.remove(platform);
                    if (!autoTaskActive.compareAndSet(false, true)) return;
                    try {
                        CommAutoSyncConfigDto current = commSyncService.loadAutoSyncConfig();
                        if (current.isSyncAfterScan()) {
                            runQuietSyncSafely(List.of(platform), current.getIntervalMinutes(), "扫岗顺手同步");
                        }
                    } finally {
                        autoTaskActive.set(false);
                    }
                },
                AFTER_SCAN_DELAY_SECONDS,
                TimeUnit.SECONDS
        );
        pendingAfterScan.put(platform, task);
    }

    /**
     * 进页静默补拉入口（非阻塞）：若配置开启且当前存在已在线且超间隔未同步的平台，异步后台拉取。
     *
     * @return true 表示已提交后台静默同步任务；false 表示无需或暂不触发
     */
    public boolean triggerOnPageOpenAsync() {
        if (commSyncService == null || commSyncService.isSyncRunning()) return false;
        CommAutoSyncConfigDto cfg = commSyncService.loadAutoSyncConfig();
        if (!cfg.isSyncOnPageOpen()) return false;
        if (isBrowserBusyOrFrozen()) return false;

        List<String> eligible = commSyncService.findEligibleAutoSyncPlatforms(null, cfg.getIntervalMinutes());
        if (eligible.isEmpty()) return false;
        if (!autoTaskActive.compareAndSet(false, true)) return false;

        executor.submit(() -> {
            try {
                runQuietSyncSafely(eligible, cfg.getIntervalMinutes(), "进页自动补拉");
            } finally {
                autoTaskActive.set(false);
            }
        });
        return true;
    }

    /**
     * 低频后台定时巡检（每分钟检查一次窗口，实际同步频率由 intervalMinutes（15~240 分钟）严格控制）。
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 45_000)
    public void periodicTick() {
        if (commSyncService == null || commSyncService.isSyncRunning()) return;
        CommAutoSyncConfigDto cfg = commSyncService.loadAutoSyncConfig();
        if (!cfg.isPeriodicEnabled()) return;
        if (!PlatformMonitorCoordinator.isWithinActiveHours(cfg.getActiveHours(), LocalTime.now())) return;
        if (isBrowserBusyOrFrozen()) return;

        List<String> eligible = commSyncService.findEligibleAutoSyncPlatforms(null, cfg.getIntervalMinutes());
        if (eligible.isEmpty()) return;
        if (!autoTaskActive.compareAndSet(false, true)) return;

        executor.submit(() -> {
            try {
                runQuietSyncSafely(eligible, cfg.getIntervalMinutes(), "后台定时拉取");
            } finally {
                autoTaskActive.set(false);
            }
        });
    }

    public boolean isAutoSyncRunning() {
        return autoTaskActive.get();
    }

    private boolean isBrowserBusyOrFrozen() {
        return monitorCoordinator != null
                && (monitorCoordinator.isMaintenanceFrozen() || monitorCoordinator.getActiveBrowserPlatform() != null);
    }

    private void runQuietSyncSafely(List<String> platforms, int minIntervalMinutes, String triggerLabel) {
        if (platforms == null || platforms.isEmpty()) return;
        for (String platform : platforms) {
            if (isBrowserBusyOrFrozen() || commSyncService.isSyncRunning()) {
                log.debug("自动同步 {} 进展已自动让路（浏览器正忙或正在同步）", platform);
                return;
            }
            boolean slotAcquired = false;
            try {
                if (monitorCoordinator != null) {
                    slotAcquired = monitorCoordinator.tryAcquireBrowserSlot(platform);
                    if (!slotAcquired) {
                        log.debug("自动同步 {} 进展未获浏览器槽位，跳过本轮", platform);
                        continue;
                    }
                }
                var res = commSyncService.syncPlatformsQuietAuto(List.of(platform), minIntervalMinutes, triggerLabel);
                if (res != null && res.getSyncedPlatformsCount() > 0) {
                    log.info("[offers-auto-sync] {} -> {}", triggerLabel, res.getSummaryMessage());
                }
            } catch (Exception e) {
                log.debug("[offers-auto-sync] {} 平台 {} 静默同步异常（忽略）: {}", triggerLabel, platform, e.getMessage());
            } finally {
                if (slotAcquired && monitorCoordinator != null) {
                    monitorCoordinator.releaseBrowserSlot(platform);
                }
            }
        }
    }
}
