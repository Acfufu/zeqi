package com.zeqi.worker.scheduler;

import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.PlatformExpectationService;
import com.zeqi.worker.manager.PlaywrightManager;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.*;

/**
 * T-18（P2）：登录态就绪自动同步平台自选求职期望钩子。
 * <p>
 * 规则：
 * 1. 监听 PlaywrightManager.LoginStatusChange，当某平台登录状态转为 true 时触发；
 * 2. 延迟 4 秒执行（避免与刚登录完成的页面跳转重叠，并做同平台防抖合并）；
 * 3. 仅在该平台从未同步过或距上次同步 > 6 小时时触发只读同步；
 * 4. 若此时已有采集任务正在占用浏览器，自动让路跳过，绝不抢占浏览器资源。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PlatformExpectationLoginSyncHook {

    private static final long LOGIN_SYNC_DELAY_SECONDS = 4L;

    private final PlaywrightManager playwrightManager;
    private final PlatformExpectationService expectationService;

    @Autowired(required = false)
    private PlatformMonitorCoordinator monitorCoordinator;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "platform-expect-login-sync");
        t.setDaemon(true);
        return t;
    });
    private record PendingSync(ScheduledFuture<?> future, long token) {}

    private final ConcurrentHashMap<String, PendingSync> pendingByPlatform = new ConcurrentHashMap<>();

    @PostConstruct
    void registerListener() {
        if (playwrightManager != null) {
            playwrightManager.addLoginStatusListener(this::onLoginStatusChange);
        }
    }

    @PreDestroy
    void shutdown() {
        pendingByPlatform.forEach((platform, pending) -> {
            pending.future().cancel(false);
            expectationService.clearAutoSyncPending(platform, pending.token());
        });
        pendingByPlatform.clear();
        scheduler.shutdownNow();
    }

    void onLoginStatusChange(PlaywrightManager.LoginStatusChange change) {
        if (change == null || change.platform() == null) {
            return;
        }
        String rawKey = change.platform().trim();
        String canonical;
        try {
            canonical = ScoringModels.normalizePlatform(rawKey);
        } catch (IllegalArgumentException ignored) {
            return;
        }
        if (!change.isLoggedIn()) {
            PendingSync prev = pendingByPlatform.remove(canonical);
            if (prev != null) {
                prev.future().cancel(false);
                expectationService.clearAutoSyncPending(canonical, prev.token());
            }
            return;
        }
        if (!expectationService.supportsExpectationDetection(canonical)) {
            return;
        }
        if (!expectationService.shouldAutoSyncOnLogin(canonical)) {
            log.debug("平台 {} 在 6 小时冷却期内，跳过登录自动同步自选期望", canonical);
            return;
        }
        PendingSync prev = pendingByPlatform.remove(canonical);
        if (prev != null) {
            prev.future().cancel(false);
        }
        long token = expectationService.markAutoSyncPending(canonical);
        ScheduledFuture<?> next = scheduler.schedule(() -> runDelayedAutoSync(rawKey, canonical, token),
                LOGIN_SYNC_DELAY_SECONDS, TimeUnit.SECONDS);
        pendingByPlatform.put(canonical, new PendingSync(next, token));
    }

    private void runDelayedAutoSync(String rawKey, String canonical, long token) {
        pendingByPlatform.compute(canonical, (k, existing) ->
                existing != null && existing.token() == token ? null : existing);
        try {
            if (!playwrightManager.isLoggedIn(rawKey)) {
                return;
            }
            if (monitorCoordinator != null && monitorCoordinator.getActiveBrowserPlatform() != null) {
                log.info("平台 {} 正在执行采集任务，登录自动同步自选期望已自动让路", monitorCoordinator.getActiveBrowserPlatform());
                return;
            }
            if (!expectationService.shouldAutoSyncOnLogin(canonical)) {
                return;
            }
            var res = expectationService.detectAndSync(canonical, true);
            log.info("登录自动同步 {} 自选求职期望完成：{}", canonical, res != null ? res.message() : "");
        } catch (Exception e) {
            log.debug("登录自动同步 {} 自选求职期望异常（忽略）: {}", canonical, e.getMessage());
        } finally {
            expectationService.clearAutoSyncPending(canonical, token);
        }
    }
}
