package com.zeqi.worker.utils;

import com.zeqi.application.entity.BossConfigEntity;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.entity.Job51ConfigEntity;
import com.zeqi.application.entity.LiepinConfigEntity;
import com.zeqi.application.entity.ZhilianConfigEntity;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.Job51Service;
import com.zeqi.application.service.LiepinService;
import com.zeqi.application.service.ZhilianService;
import com.zeqi.worker.boss.Boss;
import com.zeqi.worker.boss.BossConfig;
import com.zeqi.worker.job51.Job51Config;
import com.zeqi.worker.liepin.LiepinConfig;
import com.zeqi.worker.zhilian.ZhilianConfig;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class CollectionLimitPolicyTest {

    @Test
    void clampsHardBoundsAndEnforcesRoundLeqDailyCoupling() {
        assertEquals(CollectionLimitPolicy.MIN_MONITOR_MAX_SCAN, CollectionLimitPolicy.clampMonitorMaxScan(-10));
        assertEquals(CollectionLimitPolicy.DEFAULT_MONITOR_MAX_SCAN, CollectionLimitPolicy.clampMonitorMaxScan(null));
        assertEquals(CollectionLimitPolicy.MAX_MONITOR_MAX_SCAN, CollectionLimitPolicy.clampMonitorMaxScan(9999));

        assertEquals(CollectionLimitPolicy.MIN_FULL_MAX_SCAN, CollectionLimitPolicy.clampFullMaxScan(1));
        assertEquals(CollectionLimitPolicy.DEFAULT_FULL_MAX_SCAN, CollectionLimitPolicy.clampFullMaxScan(null));
        assertEquals(CollectionLimitPolicy.MAX_FULL_MAX_SCAN, CollectionLimitPolicy.clampFullMaxScan(5000));

        // Boss 首张卡片需要两个额度，其他平台允许仅采列表。
        assertEquals(2, CollectionLimitPolicy.clampDailyDetailLimit(1, false));
        assertEquals(2, CollectionLimitPolicy.clampMonitorDetailClickLimit(1, false, 2));
        assertEquals(2, CollectionLimitPolicy.clampFullDetailClickLimit(1, false, 2));
        assertEquals(0, CollectionLimitPolicy.clampDailyDetailLimit(0, true));
        assertEquals(300, CollectionLimitPolicy.clampDailyDetailLimit(1200, false));

        // 单轮详情上限强制 ≤ 每日总上限
        assertEquals(20, CollectionLimitPolicy.clampMonitorDetailClickLimit(50, false, 20));
        assertEquals(20, CollectionLimitPolicy.clampFullDetailClickLimit(150, false, 20));
        assertEquals(0, CollectionLimitPolicy.clampFullDetailClickLimit(60, true, 0));

        // 冷却、排期、每日投递上限
        assertEquals(1, CollectionLimitPolicy.clampDetailCooldownHours(0));
        assertEquals(168, CollectionLimitPolicy.clampDetailCooldownHours(999));
        assertEquals(10, CollectionLimitPolicy.clampMonitorIntervalMinutes(2));
        assertEquals(360, CollectionLimitPolicy.clampMonitorIntervalMinutes(1440));
        assertEquals(1, CollectionLimitPolicy.clampDailyDeliverLimit(-5));
        assertEquals(100, CollectionLimitPolicy.clampDailyDeliverLimit(500));

        // 单次手动批量确认投递上限 [1, 30]，默认 10
        assertEquals(10, CollectionLimitPolicy.clampManualBatchDeliverLimit(null));
        assertEquals(1, CollectionLimitPolicy.clampManualBatchDeliverLimit(0));
        assertEquals(1, CollectionLimitPolicy.clampManualBatchDeliverLimit(-8));
        assertEquals(15, CollectionLimitPolicy.clampManualBatchDeliverLimit(15));
        assertEquals(30, CollectionLimitPolicy.clampManualBatchDeliverLimit(30));
        assertEquals(30, CollectionLimitPolicy.clampManualBatchDeliverLimit(99));

        // 24h 风控冷却减半保护
        assertEquals(60, CollectionLimitPolicy.resolveEffectivePerRunDetailLimit(60, false));
        assertEquals(30, CollectionLimitPolicy.resolveEffectivePerRunDetailLimit(60, true));
        assertEquals(5, CollectionLimitPolicy.resolveEffectivePerRunDetailLimit(8, true));
        assertEquals(3, CollectionLimitPolicy.resolveEffectivePerRunDetailLimit(3, true));
        assertEquals(0, CollectionLimitPolicy.resolveEffectivePerRunDetailLimit(0, true));
    }

    @Test
    void bossFullDeliverySkipsCompleteExistingJobsByDefaultAndRespectsSharedBudget() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 2, 14, 0);

        BossJobDataEntity completeExisting = new BossJobDataEntity();
        completeExisting.setEncryptId("e_full_ok");
        completeExisting.setEncryptUserId("u1");
        completeExisting.setSalary("20-30K");
        completeExisting.setExperience("3-5年");
        completeExisting.setDegree("本科");
        completeExisting.setDeliveryStatus("未投递");
        completeExisting.setJobDescription("负责 AI 产品规划与模型落地");

        Boss.ListCardSnapshot unchangedSnap = new Boss.ListCardSnapshot(
                "e_full_ok", "u1", "AI产品经理", "20-30K", "3-5年", "本科", null, null, null);

        // 默认 fullRefreshExisting = false：已有完整 JD 且无变动的老岗零点击刷新
        assertEquals(Boss.CardScanAction.LIST_ONLY_REFRESH, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, completeExisting, unchangedSnap, Set.of(),
                0, 60, 0, 150, 24, now, false));

        // 显式开启 fullRefreshExisting = true：预算内允许重刷，预算耗尽记断点顺延
        assertEquals(Boss.CardScanAction.FETCH_DETAIL_FALLBACK, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, completeExisting, unchangedSnap, Set.of(),
                10, 60, 10, 150, 24, now, true));
        assertEquals(Boss.CardScanAction.DEFER_DETAIL, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, completeExisting, unchangedSnap, Set.of(),
                60, 60, 60, 150, 24, now, true));

        // 缺失 JD 的老岗：即使默认关闭重刷，也自动补抓详情；若日总预算用尽则顺延断点
        BossJobDataEntity missingJd = new BossJobDataEntity();
        missingJd.setEncryptId("e_no_jd");
        missingJd.setEncryptUserId("u2");
        missingJd.setDeliveryStatus("未投递");
        missingJd.setJobDescription("   ");
        assertEquals(Boss.CardScanAction.FETCH_DETAIL_FALLBACK, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, missingJd, null, Set.of(),
                0, 60, 0, 150, 24, now, false));
        assertEquals(Boss.CardScanAction.DEFER_DETAIL, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, missingJd, null, Set.of(),
                10, 60, 150, 150, 24, now, false));

        missingJd.setDeliveryStatus("已投递");
        assertEquals(Boss.CardScanAction.FETCH_DETAIL_FALLBACK, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, missingJd, null, Set.of(),
                0, 60, 0, 150, 24, now, false));
        assertEquals(Boss.CardScanAction.LIST_ONLY_REFRESH, Boss.decideCardScanAction(
                Boss.ExecutionMode.MONITOR_SCAN, missingJd, null, Set.of(),
                0, 15, 0, 150, 24, now, false));

        // 列表层薪资异动岗：立即点详情核对
        Boss.ListCardSnapshot changedSnap = new Boss.ListCardSnapshot(
                "e_full_ok", "u1", "AI产品经理", "25-35K", "3-5年", "本科", null, null, null);
        assertEquals(Boss.CardScanAction.FETCH_DETAIL_CHANGED, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, completeExisting, changedSnap, Set.of(),
                0, 60, 0, 150, 24, now, false));

        // 纯新岗在深度模式下同样遵守单轮和每日共享总上限
        assertEquals(Boss.CardScanAction.FETCH_DETAIL_NEW, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, null, null, Set.of(),
                59, 60, 149, 150, 24, now, false));
        assertEquals(Boss.CardScanAction.DEFER_DETAIL, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, null, null, Set.of(),
                60, 60, 60, 150, 24, now, false));
        assertEquals(Boss.CardScanAction.DEFER_DETAIL, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, null, null, Set.of(),
                10, 60, 150, 150, 24, now, false));

        // 用户已忽略岗永不点击详情
        completeExisting.setUserIgnored(1);
        assertEquals(Boss.CardScanAction.LIST_ONLY_REFRESH, Boss.decideCardScanAction(
                Boss.ExecutionMode.FULL_DELIVERY, completeExisting, changedSnap, Set.of(),
                0, 60, 0, 150, 24, now, true));
    }

    @Test
    void verifyCircuitBreakerTripsOnFirstMonitorHitAndSecondFullModeHit() {
        assertFalse(Boss.shouldTripVerifyCircuitBreaker(Boss.ExecutionMode.MONITOR_SCAN, 0));
        assertTrue(Boss.shouldTripVerifyCircuitBreaker(Boss.ExecutionMode.MONITOR_SCAN, 1));

        assertFalse(Boss.shouldTripVerifyCircuitBreaker(Boss.ExecutionMode.FULL_DELIVERY, 0));
        assertFalse(Boss.shouldTripVerifyCircuitBreaker(Boss.ExecutionMode.FULL_DELIVERY, 1));
        assertTrue(Boss.shouldTripVerifyCircuitBreaker(Boss.ExecutionMode.FULL_DELIVERY, 2));
        assertTrue(Boss.shouldTripVerifyCircuitBreaker(Boss.ExecutionMode.FULL_DELIVERY, 3));
    }

    @Test
    void secondBossWorkerTripsAfterFirstWorkerAlreadySawAVerification() {
        var counter = new AtomicInteger();
        var config = new BossConfig();
        config.setCityCode(List.of());
        var firstTrack = new Boss(null, null, null);
        firstTrack.setConfig(config);
        var secondTrack = new Boss(null, null, null);
        secondTrack.setConfig(config);
        Page verifiedPage = mock(Page.class);
        when(verifiedPage.url()).thenReturn("https://www.zhipin.com/web/geek/jobs");

        try (var alerts = mockStatic(Bot.class); var timings = mockStatic(PlaywrightUtil.class)) {
            firstTrack.executeWithSummary(counter);
            ReflectionTestUtils.invokeMethod(firstTrack, "waitForSliderVerify", verifiedPage);
            assertEquals(1, counter.get());

            secondTrack.executeWithSummary(counter);
            var failure = assertThrows(RuntimeException.class,
                    () -> ReflectionTestUtils.invokeMethod(secondTrack, "waitForSliderVerify", verifiedPage));
            assertTrue(failure.getMessage().contains("累计触发 2 次"));
            assertEquals(2, counter.get());
        }
    }

    @Test
    void allFourPlatformConfigSanitizersClampAndCoupleLimits() {
        BossConfigEntity boss = new BossConfigEntity();
        boss.setMonitorMaxScan(999);
        boss.setFullMaxScan(9999);
        boss.setMonitorDailyDetailLimit(40);
        boss.setMonitorDetailClickLimit(50);
        boss.setFullDetailClickLimit(150);
        boss.setFullRefreshExisting(9);
        boss.setDailyGreetLimit(500);
        boss.setManualBatchDeliverLimit(60);
        BossService.sanitizeBossCollectionLimits(boss, null);
        assertEquals(150, boss.getMonitorMaxScan());
        assertEquals(300, boss.getFullMaxScan());
        assertEquals(40, boss.getMonitorDailyDetailLimit());
        assertEquals(40, boss.getMonitorDetailClickLimit());
        assertEquals(40, boss.getFullDetailClickLimit());
        assertEquals(0, boss.getFullRefreshExisting());
        assertEquals(100, boss.getDailyGreetLimit());
        assertEquals(30, boss.getManualBatchDeliverLimit());

        Job51ConfigEntity j51 = new Job51ConfigEntity();
        j51.setMonitorMaxScan(2);
        j51.setFullMaxScan(10);
        j51.setMonitorDailyDetailLimit(800);
        j51.setFullDetailClickLimit(250);
        j51.setManualBatchDeliverLimit(0);
        Job51Service.sanitizeJob51CollectionLimits(j51);
        assertEquals(5, j51.getMonitorMaxScan());
        assertEquals(20, j51.getFullMaxScan());
        assertEquals(300, j51.getMonitorDailyDetailLimit());
        assertEquals(150, j51.getFullDetailClickLimit());
        assertEquals(1, j51.getManualBatchDeliverLimit());

        LiepinConfigEntity lp = new LiepinConfigEntity();
        lp.setMonitorMaxScan(500);
        lp.setFullMaxScan(600);
        lp.setMonitorDailyDetailLimit(0);
        lp.setMonitorDetailClickLimit(20);
        lp.setFullDetailClickLimit(60);
        LiepinService.sanitizeLiepinCollectionLimits(lp);
        assertEquals(150, lp.getMonitorMaxScan());
        assertEquals(300, lp.getFullMaxScan());
        assertEquals(0, lp.getMonitorDailyDetailLimit());
        assertEquals(0, lp.getMonitorDetailClickLimit());
        assertEquals(0, lp.getFullDetailClickLimit());
        assertEquals(10, lp.getManualBatchDeliverLimit());

        ZhilianConfigEntity zl = new ZhilianConfigEntity();
        zl.setFullMaxScan(999);
        zl.setMonitorDailyDetailLimit(35);
        zl.setFullDetailClickLimit(90);
        zl.setFullRefreshExisting(1);
        zl.setManualBatchDeliverLimit(25);
        ZhilianService.sanitizeZhilianCollectionLimits(zl, null);
        assertEquals(300, zl.getFullMaxScan());
        assertEquals(35, zl.getMonitorDailyDetailLimit());
        assertEquals(35, zl.getFullDetailClickLimit());
        assertEquals(1, zl.getFullRefreshExisting());
        assertEquals(25, zl.getManualBatchDeliverLimit());
    }

    @Test
    void jobTrackServicePropagatesFullCollectionFieldsAcrossAllFourPlatforms() {
        JobTrackService trackService = new JobTrackService(null, null);
        JobTrackEntity track = new JobTrackEntity();
        track.setId(1L);
        track.setName("AI产品");
        track.setSearchKeywordsJson("[\"AI产品\"]");

        BossConfig bossBase = new BossConfig();
        bossBase.setFullMaxScan(180);
        bossBase.setFullDetailClickLimit(90);
        bossBase.setFullRefreshExisting(true);
        BossConfig bossRuntime = trackService.buildRuntimeBossConfig(bossBase, track, null);
        assertEquals(180, bossRuntime.getFullMaxScan());
        assertEquals(90, bossRuntime.getFullDetailClickLimit());
        assertEquals(Boolean.TRUE, bossRuntime.getFullRefreshExisting());

        LiepinConfig lpBase = new LiepinConfig();
        lpBase.setFullMaxScan(160);
        lpBase.setFullDetailClickLimit(75);
        lpBase.setFullRefreshExisting(true);
        LiepinConfig lpRuntime = trackService.buildRuntimeLiepinConfig(lpBase, track, null);
        assertEquals(160, lpRuntime.getFullMaxScan());
        assertEquals(75, lpRuntime.getFullDetailClickLimit());
        assertEquals(Boolean.TRUE, lpRuntime.getFullRefreshExisting());

        ZhilianConfig zlBase = new ZhilianConfig();
        zlBase.setFullMaxScan(140);
        zlBase.setFullDetailClickLimit(70);
        zlBase.setFullRefreshExisting(false);
        ZhilianConfig zlRuntime = trackService.buildRuntimeZhilianConfig(zlBase, track, null);
        assertEquals(140, zlRuntime.getFullMaxScan());
        assertEquals(70, zlRuntime.getFullDetailClickLimit());
        assertEquals(Boolean.FALSE, zlRuntime.getFullRefreshExisting());

        Job51Config j51Base = new Job51Config();
        j51Base.setFullMaxScan(200);
        j51Base.setFullDetailClickLimit(80);
        j51Base.setFullRefreshExisting(true);
        Job51Config j51Runtime = trackService.buildRuntimeJob51Config(j51Base, track, null);
        assertEquals(200, j51Runtime.getFullMaxScan());
        assertEquals(80, j51Runtime.getFullDetailClickLimit());
        assertEquals(Boolean.TRUE, j51Runtime.getFullRefreshExisting());
    }
}
