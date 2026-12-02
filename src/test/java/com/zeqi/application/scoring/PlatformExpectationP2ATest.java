package com.zeqi.application.scoring;

import com.zeqi.application.entity.BossConfigEntity;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.MarketInsightModels;
import com.zeqi.application.scoring.dto.PlatformExpectationModels.*;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.entity.PlatformExpectationBindingEntity;
import com.zeqi.application.scoring.entity.PlatformExpectationSyncStateEntity;
import com.zeqi.application.scoring.mapper.PlatformExpectationBindingMapper;
import com.zeqi.application.scoring.mapper.PlatformExpectationSyncStateMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.service.*;
import com.zeqi.application.service.BossService;
import com.zeqi.worker.boss.BossPlatformFeedProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * T-18（P2-A）：通用自选期望底座、登录 6h 节流、方案 A 对账边界、两阶段收藏同步与行情来源保护单测。
 */
class PlatformExpectationP2ATest {

    @TempDir
    Path tempDir;

    @Test
    void schemaInitializerCreatesExpectationTablesAndFourPlatformSourceColumns() throws Exception {
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + tempDir.resolve("p2a-schema.db"));
        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("CREATE TABLE boss_data (id INTEGER PRIMARY KEY AUTOINCREMENT, encrypt_id TEXT, job_name TEXT, recruitment_status TEXT, created_at TEXT, updated_at TEXT)");
            stmt.executeUpdate("CREATE TABLE boss_config (id INTEGER PRIMARY KEY AUTOINCREMENT, keywords TEXT)");
            stmt.executeUpdate("CREATE TABLE zhilian_data (id INTEGER PRIMARY KEY AUTOINCREMENT, job_id TEXT, job_title TEXT)");
            stmt.executeUpdate("CREATE TABLE zhilian_config (id INTEGER PRIMARY KEY AUTOINCREMENT, keywords TEXT)");
            stmt.executeUpdate("CREATE TABLE liepin_data (job_id BIGINT PRIMARY KEY, job_title TEXT)");
            stmt.executeUpdate("CREATE TABLE liepin_config (id INTEGER PRIMARY KEY AUTOINCREMENT, keywords TEXT)");
            stmt.executeUpdate("CREATE TABLE job51_data (job_id BIGINT PRIMARY KEY, job_title TEXT)");
            stmt.executeUpdate("CREATE TABLE job51_config (id INTEGER PRIMARY KEY AUTOINCREMENT, keywords TEXT)");
        }

        new ScoringSchemaInitializer(ds).ensureSchema();

        try (Connection conn = ds.getConnection(); Statement stmt = conn.createStatement()) {
            for (String table : List.of("boss_data", "zhilian_data", "liepin_data", "job51_data")) {
                Set<String> cols = readColumns(stmt, table);
                assertTrue(cols.contains("source_type"), table + " 缺少 source_type");
                assertTrue(cols.contains("source_expect_id"), table + " 缺少 source_expect_id");
                assertTrue(cols.contains("source_expect_label"), table + " 缺少 source_expect_label");
                assertTrue(cols.contains("is_platform_favorite"), table + " 缺少 is_platform_favorite");
            }
            for (String cfg : List.of("boss_config", "zhilian_config", "liepin_config", "job51_config")) {
                Set<String> cols = readColumns(stmt, cfg);
                assertTrue(cols.contains("enable_expect_feed"), cfg + " 缺少 enable_expect_feed");
                assertTrue(cols.contains("enable_keyword_search"), cfg + " 缺少 enable_keyword_search");
            }
            Set<String> bindingCols = readColumns(stmt, "platform_expectation_binding");
            assertTrue(bindingCols.containsAll(List.of("platform", "expect_id", "expect_label", "track_id", "enabled", "removed_on_platform", "dismissed")));
            Set<String> syncCols = readColumns(stmt, "platform_expectation_sync_state");
            assertTrue(syncCols.containsAll(List.of("platform", "last_synced_at", "auto_enabled_once")));
        }
    }

    @Test
    void bossJsonParsersExtractExpectationsAndFavoritesAccurately() {
        String expectJson = """
                {
                  "code": 0,
                  "zpData": {
                    "expectList": [
                      {
                        "encryptExpectId": "exp_001",
                        "positionName": "AI产品经理",
                        "position": 110101,
                        "locationName": "北京",
                        "location": 101010100,
                        "lowSalary": 25,
                        "highSalary": 40
                      },
                      {
                        "expectId": "exp_002",
                        "positionName": "大模型运营",
                        "locationName": "上海",
                        "salaryDesc": "20-35K"
                      }
                    ]
                  }
                }
                """;
        List<DetectedExpectation> expectations = BossPlatformFeedProvider.parseExpectationsFromJson(expectJson);
        assertEquals(2, expectations.size());
        assertEquals("exp_001", expectations.get(0).expectId());
        assertEquals("AI产品经理", expectations.get(0).positionName());
        assertEquals("北京", expectations.get(0).cityName());
        assertEquals("101010100", expectations.get(0).cityCode());
        assertEquals(25, expectations.get(0).salaryMinK());
        assertEquals(40, expectations.get(0).salaryMaxK());
        assertEquals("25-40K", expectations.get(0).salaryDesc());
        assertEquals(20, expectations.get(1).salaryMinK());
        assertEquals(35, expectations.get(1).salaryMaxK());

        String favJson = """
                {
                  "code": 0,
                  "zpData": {
                    "jobList": [
                      {
                        "encryptJobId": "job_abc",
                        "encryptBossId": "boss_xyz",
                        "jobName": "高级AI产品经理",
                        "brandName": "星河智能",
                        "salaryDesc": "30-50K·15薪",
                        "cityName": "北京",
                        "areaDistrict": "海淀区",
                        "jobExperience": "3-5年",
                        "jobDegree": "本科",
                        "jobLabels": ["双休", "年终奖"]
                      }
                    ]
                  }
                }
                """;
        List<PlatformFavoriteItem> favs = BossPlatformFeedProvider.parseFavoritesFromJson(favJson);
        assertEquals(1, favs.size());
        assertEquals("job_abc", favs.get(0).externalJobKey());
        assertEquals("boss_xyz", favs.get(0).encryptUserId());
        assertEquals("高级AI产品经理", favs.get(0).jobName());
        assertEquals("北京·海淀区", favs.get(0).location());
        assertEquals("https://www.zhipin.com/job_detail/job_abc.html", favs.get(0).jobUrl());
    }

    @Test
    void optionAReconcileRespectsAutoEnableOnceSmartBindingAndSafeRemoval() {
        InMemoryExpectationStore store = new InMemoryExpectationStore();
        JobTrackService trackService = mock(JobTrackService.class);
        BossService bossService = mock(BossService.class);
        PlatformExpectationService service = new PlatformExpectationService(store.bindingMapper, store.syncStateMapper);
        service.setJobTrackServiceForTesting(trackService);
        service.setBossServiceForTesting(bossService);

        // 场景 1：已有自定义默认主岗「ai」，Boss 探测到 1 条同名轨「AI产品经理」与 1 条全新平台方向「运维工程师」->
        // 同名轨自动合并挂载；全新平台方向自动导入为独立可见可选的 JobTrack（不覆盖 ai）；首次自动启用 enable_expect_feed=1
        JobTrackEntity customAiTrack = makeTrack(1L, "ai", 1, "[\"ai\"]");
        JobTrackEntity existingPmTrack = makeTrack(2L, "AI产品经理", 0, "[\"AI产品经理\"]");
        List<JobTrackEntity> trackRepo = new ArrayList<>(List.of(customAiTrack, existingPmTrack));
        when(trackService.listTrackEntities()).thenAnswer(inv -> new ArrayList<>(trackRepo));
        AtomicLong nextTrackId = new AtomicLong(10L);
        when(trackService.createTrack(any())).thenAnswer(inv -> {
            com.zeqi.application.scoring.dto.JobTrackModels.CreateJobTrackRequest req = inv.getArgument(0);
            long tid = nextTrackId.incrementAndGet();
            JobTrackEntity added = makeTrack(tid, req.getName(), 0, "[\"" + req.getName() + "\"]");
            trackRepo.add(added);
            return com.zeqi.application.scoring.dto.JobTrackModels.JobTrackDto.builder()
                    .id(tid).name(req.getName()).profileId(tid).enabled(true).build();
        });

        var firstResult = service.reconcileDetectedExpectations("boss", ExpectationDetectionResult.success(
                "boss", "ok", List.of(
                        new DetectedExpectation("e1", "AI产品经理 · 北京", "AI产品经理", null, "北京", "101010100", "25-40K", 25, 40),
                        new DetectedExpectation("e2", "运维工程师 · 南宁", "运维工程师", null, "南宁", "101300100", "8-12K", 8, 12)
                )));
        assertTrue(firstResult.autoEnabledNow());
        verify(bossService, times(1)).saveOrUpdateFirstSelective(argThat(c -> Integer.valueOf(1).equals(c.getEnableExpectFeed())));
        verify(trackService, times(1)).ensureTrackBoundToPlatform(2L, "boss"); // 同名方向自动合并挂载
        verify(trackService, times(1)).createTrack(argThat(req -> "运维工程师".equals(req.getName()))); // 全新自选方向自动导入建轨
        assertEquals(2, store.bindings.size());
        assertEquals(2L, store.findByExpectId("e1").getTrackId());
        assertEquals(11L, store.findByExpectId("e2").getTrackId());
        assertEquals(1, store.findByExpectId("e2").getEnabled());

        // 场景 2：二次同步（e1 薪资变化，e2 已被用户手动删除标记 dismissed=1）->
        // 不再重复自动启用 enable_expect_feed；e1 保持原绑定且刷新薪资；e2 绝不强行重建轨道！
        PlatformExpectationBindingEntity dismissedE2 = store.findByExpectId("e2");
        dismissedE2.setTrackId(null);
        dismissedE2.setEnabled(0);
        dismissedE2.setDismissed(1);
        trackRepo.removeIf(t -> Long.valueOf(11L).equals(t.getId()));

        var secondResult = service.reconcileDetectedExpectations("boss", ExpectationDetectionResult.success(
                "boss", "ok", List.of(
                        new DetectedExpectation("e1", "AI产品经理 · 北京", "AI产品经理", null, "北京", "101010100", "30-50K", 30, 50),
                        new DetectedExpectation("e2", "运维工程师 · 南宁", "运维工程师", null, "南宁", "101300100", "8-12K", 8, 12)
                )));
        assertFalse(secondResult.autoEnabledNow());
        verify(bossService, times(1)).saveOrUpdateFirstSelective(any()); // 仍只被首次自动打开过 1 次
        verify(trackService, times(1)).createTrack(any()); // dismissed=1 的方向绝不复活重建！

        PlatformExpectationBindingEntity e1 = store.findByExpectId("e1");
        PlatformExpectationBindingEntity e2After = store.findByExpectId("e2");
        assertNotNull(e1);
        assertEquals("30-50K", e1.getSalaryDesc());
        assertEquals(2L, e1.getTrackId());
        assertNotNull(e2After);
        assertNull(e2After.getTrackId());
        assertEquals(1, e2After.getDismissed());

        // 场景 3：用户在平台删除了 e2 -> 仅标 removedOnPlatform=1 且停用采集，不删除记录与轨道
        service.reconcileDetectedExpectations("boss", ExpectationDetectionResult.success(
                "boss", "ok", List.of(
                        new DetectedExpectation("e1", "AI产品经理 · 北京", "AI产品经理", null, "北京", "101010100", "30-50K", 30, 50)
                )));
        PlatformExpectationBindingEntity removedE2 = store.findByExpectId("e2");
        assertNotNull(removedE2);
        assertEquals(1, removedE2.getRemovedOnPlatform());
        assertEquals(0, removedE2.getEnabled());
    }

    @Test
    void loginAutoSyncThrottleEnforcesSixHourCooldown() {
        InMemoryExpectationStore store = new InMemoryExpectationStore();
        PlatformExpectationProvider provider = mock(PlatformExpectationProvider.class);
        when(provider.supportsExpectationDetection("boss")).thenReturn(true);

        PlatformExpectationService service = new PlatformExpectationService(store.bindingMapper, store.syncStateMapper);
        service.setExpectationProvidersForTesting(List.of(provider));

        assertTrue(service.shouldAutoSyncOnLogin("boss"), "从未同步过的平台首次登录应允许自动同步");

        PlatformExpectationSyncStateEntity recent = new PlatformExpectationSyncStateEntity();
        recent.setPlatform("boss");
        recent.setLastSyncedAt(LocalDateTime.now().minusHours(2));
        store.syncStates.put("boss", recent);
        assertFalse(service.shouldAutoSyncOnLogin("boss"), "6 小时内重复登录应跳过自动同步");

        recent.setLastSyncedAt(LocalDateTime.now().minusHours(7));
        assertTrue(service.shouldAutoSyncOnLogin("boss"), "超过 6 小时后应再次允许自动同步");
    }

    @Test
    void favoriteSyncZeroClicksCompleteExistingJobsAndCapsBackfillAtFifteen() {
        InMemoryExpectationStore store = new InMemoryExpectationStore();
        BossService bossService = mock(BossService.class);
        PlatformCommFetcher commFetcher = mock(PlatformCommFetcher.class);
        PlatformExpectationService service = new PlatformExpectationService(store.bindingMapper, store.syncStateMapper);
        service.setBossServiceForTesting(bossService);
        service.setCommFetcherForTesting(commFetcher);

        // 1 条已有完整 JD 的老岗（通过关键词搜索入库）
        BossJobDataEntity existingComplete = new BossJobDataEntity();
        existingComplete.setId(100L);
        existingComplete.setEncryptId("old_complete_1");
        existingComplete.setEncryptUserId("hr_1");
        existingComplete.setJobName("AI产品经理");
        existingComplete.setCompanyName("老牌公司");
        existingComplete.setJobDescription("已有完整 JD 正文，不需要重复补抓");
        existingComplete.setSourceType(CanonicalJob.SOURCE_KEYWORD_SEARCH);
        LocalDateTime originalUpdatedAt = LocalDateTime.of(2026, 1, 1, 10, 0);
        existingComplete.setUpdatedAt(originalUpdatedAt);

        when(bossService.listAllBossJobs()).thenReturn(List.of(existingComplete));
        BossConfigEntity cfg = new BossConfigEntity();
        cfg.setMonitorDailyDetailLimit(150);
        when(bossService.getFirstConfig()).thenReturn(cfg);
        when(bossService.reserveDetailAttempt(any(LocalDate.class), eq(150))).thenReturn(true);

        AtomicLong idSeq = new AtomicLong(200L);
        doAnswer(inv -> {
            BossJobDataEntity inserted = inv.getArgument(0);
            inserted.setId(idSeq.incrementAndGet());
            return null;
        }).when(bossService).insertBossJob(any(BossJobDataEntity.class));

        when(commFetcher.fetchSingleJobDetail(eq("boss"), anyString(), anyString())).thenAnswer(inv ->
                new PlatformCommFetcher.FetchedJobDetail(
                        PlatformCommFetcher.STATUS_SUCCESS, "ok", inv.getArgument(2), "u1",
                        "收藏岗", "测试公司", "25-40K", "北京", "3-5年", "本科",
                        "互联网", "100-499人", "B轮", "朝阳区", "张女士", "HR", "刚刚活跃",
                        "完整补抓 JD 正文", "[\"双休\"]", inv.getArgument(1)
                ));

        List<PlatformFavoriteItem> fetched = new ArrayList<>();
        fetched.add(new PlatformFavoriteItem("old_complete_1", "hr_1", "AI产品经理", "老牌公司",
                "25-40K", "北京", null, null, null, null, null, null, null, null,
                "https://www.zhipin.com/job_detail/old_complete_1.html", null));
        for (int i = 1; i <= 20; i++) {
            fetched.add(new PlatformFavoriteItem("new_fav_" + i, "hr_n_" + i, "新收藏岗" + i, "公司" + i,
                    "20-35K", "北京", null, null, null, null, null, null, null, null,
                    "https://www.zhipin.com/job_detail/new_fav_" + i + ".html", null));
        }

        FavoriteSyncResponse resp = service.reconcileBossFavorites(fetched);
        assertTrue(resp.success());
        assertEquals(21, resp.totalFetched());
        assertEquals(20, resp.newlyInserted());
        assertEquals(1, resp.existingMarked());
        assertEquals(PlatformExpectationService.FAVORITE_MAX_DETAIL_BACKFILL_PER_SYNC, resp.detailsBackfilled());
        assertEquals(5, resp.remainingMissingDetails());

        // 老岗 0 点击打标，绝不触发详情补抓，也绝不改 updated_at / source_type
        verify(bossService, times(1)).markBossJobFavorite(100L, true);
        verify(commFetcher, never()).fetchSingleJobDetail(eq("boss"), anyString(), eq("old_complete_1"));
        assertEquals(originalUpdatedAt, existingComplete.getUpdatedAt());
        assertEquals(CanonicalJob.SOURCE_KEYWORD_SEARCH, existingComplete.getSourceType());
        // 严格只补抓了 15 次且每次都从共享日桶扣减
        verify(bossService, times(15)).reserveDetailAttempt(any(LocalDate.class), eq(150));
        verify(commFetcher, times(15)).fetchSingleJobDetail(eq("boss"), anyString(), anyString());
    }

    @Test
    void sourceFilterDecouplesFavoriteFromDiscoveryAndProtectsMarketInsightsObjectivity() {
        // 1. 关键词发现且后来被手机收藏的岗位：同时命中 KEYWORD_SEARCH（保持行情客观）和 PLATFORM_FAVORITE（方便筛收藏）
        BossJobDataEntity kwFavJob = makeJob(1L, "k1", "AI产品经理", "20-30K", CanonicalJob.SOURCE_KEYWORD_SEARCH, 1);
        BossJobDataEntity expectJob = makeJob(2L, "e1", "高级AI产品", "40-60K", CanonicalJob.SOURCE_PLATFORM_EXPECT_FEED, 0);
        BossJobDataEntity pureFavJob = makeJob(3L, "f1", "大模型产品总监", "50-70K", CanonicalJob.SOURCE_PLATFORM_FAVORITE, 1);

        assertTrue(BossRecommendationService.matchesSourceFilter(kwFavJob, "KEYWORD_SEARCH"));
        assertTrue(BossRecommendationService.matchesSourceFilter(kwFavJob, "PLATFORM_FAVORITE"));
        assertFalse(BossRecommendationService.matchesSourceFilter(kwFavJob, "PLATFORM_EXPECT_FEED"));
        assertTrue(BossRecommendationService.matchesSourceFilter(expectJob, "PLATFORM_EXPECT_FEED"));
        assertFalse(BossRecommendationService.matchesSourceFilter(expectJob, "KEYWORD_SEARCH"));

        // 2. 行情大盘（方案 A）：默认 ALL 统计全部 3 条并显式报告 66.7% 个性化推荐/收藏占比；
        //    一键切 KEYWORD_SEARCH 后排除推荐流与纯收藏高薪样本，只保留客观搜索中位数 25K！
        BossService bossService = mock(BossService.class);
        when(bossService.listAllBossJobs()).thenReturn(List.of(kwFavJob, expectJob, pureFavJob));
        MarketInsightService insightService = new MarketInsightService(bossService, null);

        MarketInsightModels.MarketInsightResponse allResp = insightService.getPlatformMarketInsights(
                "boss", null, null, null, null, null, null, null, false, 0, true, null, null, true, null, "ALL");
        assertEquals(3, allResp.getMeta().getUniqueJobCount());
        assertEquals("ALL", allResp.getMeta().getSourceFilter());
        assertEquals(1, allResp.getMeta().getKeywordSearchSampleCount());
        assertEquals(1, allResp.getMeta().getExpectFeedSampleCount());
        assertEquals(2, allResp.getMeta().getFavoriteSampleCount());
        assertTrue(allResp.getMeta().getPersonalizedRatioPct() > 60.0);

        MarketInsightModels.MarketInsightResponse objectiveResp = insightService.getPlatformMarketInsights(
                "boss", null, null, null, null, null, null, null, false, 0, true, null, null, true, null, "KEYWORD_SEARCH");
        assertEquals(1, objectiveResp.getMeta().getUniqueJobCount());
        assertEquals("KEYWORD_SEARCH", objectiveResp.getMeta().getSourceFilter());
        assertEquals(25.0, objectiveResp.getKpi().getSalaryMedianK());
        assertEquals(0.0, objectiveResp.getMeta().getPersonalizedRatioPct());
    }

    @Test
    void bossFavoriteParserSupportsLiveInteractionCardListPayload() {
        String liveJson = """
                {
                  "code": 0,
                  "message": "Success",
                  "zpData": {
                    "hasMore": false,
                    "totalCount": 1,
                    "cardList": [
                      {
                        "encryptJobId": "0c7340471011252b0n152d20FlRY",
                        "encryptBossId": "0ebc92de42377ec01nZ_2dq0GFM~",
                        "jobName": "电商客服主管",
                        "brandName": "广西寰桂臻品科技",
                        "salaryDesc": "6-7K",
                        "cityName": "",
                        "areaDistrict": null,
                        "jobExperience": "3-5年",
                        "jobDegree": "大专",
                        "industryName": "电商",
                        "scaleName": "20-99人",
                        "brandStageName": "未融资",
                        "bossName": "刘先生",
                        "bossTitle": "HRBP",
                        "online": true,
                        "jobValidStatus": 1,
                        "jobLabels": ["南宁 青秀区 民族大道", "3-5年", "大专"]
                      },
                      {
                        "encryptJobId": "50fa58c1d97bc9b80nZz0tS_FFtQ",
                        "encryptBossId": "u_closed",
                        "jobName": "运维工程师",
                        "brandName": "信路威",
                        "salaryDesc": "10-15K·14薪",
                        "cityName": "南宁",
                        "areaDistrict": "良庆区",
                        "jobValidStatus": 2
                      }
                    ]
                  }
                }
                """;
        List<PlatformFavoriteItem> items = BossPlatformFeedProvider.parseFavoritesFromJson(liveJson);
        assertEquals(2, items.size());
        PlatformFavoriteItem item = items.get(0);
        assertEquals("0c7340471011252b0n152d20FlRY", item.externalJobKey());
        assertEquals("0ebc92de42377ec01nZ_2dq0GFM~", item.encryptUserId());
        assertEquals("电商客服主管", item.jobName());
        assertEquals("广西寰桂臻品科技", item.companyName());
        assertEquals("6-7K", item.salary());
        assertEquals("南宁 青秀区 民族大道", item.location());
        assertEquals("在线", item.hrActiveStatus());
        assertFalse(item.platformClosed());
        assertEquals("https://www.zhipin.com/job_detail/0c7340471011252b0n152d20FlRY.html", item.jobUrl());

        PlatformFavoriteItem closedItem = items.get(1);
        assertEquals("50fa58c1d97bc9b80nZz0tS_FFtQ", closedItem.externalJobKey());
        assertEquals("南宁·良庆区", closedItem.location());
        assertTrue(closedItem.platformClosed());
    }

    // ==================== 辅助构造 ====================

    private static Set<String> readColumns(Statement stmt, String table) throws Exception {
        Set<String> cols = new HashSet<>();
        try (ResultSet rs = stmt.executeQuery("PRAGMA table_info('" + table + "')")) {
            while (rs.next()) cols.add(rs.getString("name"));
        }
        return cols;
    }

    private static JobTrackEntity makeTrack(Long id, String name, int isDefault, String keywordsJson) {
        JobTrackEntity t = new JobTrackEntity();
        t.setId(id);
        t.setName(name);
        t.setIsDefault(isDefault);
        t.setEnabled(1);
        t.setSearchKeywordsJson(keywordsJson);
        return t;
    }

    private static BossJobDataEntity makeJob(Long id, String eid, String title, String salary, String sourceType, int fav) {
        BossJobDataEntity j = new BossJobDataEntity();
        j.setId(id);
        j.setEncryptId(eid);
        j.setEncryptUserId("u_" + eid);
        j.setJobName(title);
        j.setCompanyName("公司" + id);
        j.setSalary(salary);
        j.setLocation("北京·朝阳区");
        j.setDeliveryStatus("未投递");
        j.setObservationStatus(BossService.OBS_ACTIVE);
        j.setSourceType(sourceType);
        j.setIsPlatformFavorite(fav);
        j.setCreatedAt(LocalDateTime.now());
        j.setFirstSeenAt(LocalDateTime.now());
        j.setLastSeenAt(LocalDateTime.now());
        return j;
    }

    private static class InMemoryExpectationStore {
        final List<PlatformExpectationBindingEntity> bindings = new ArrayList<>();
        final Map<String, PlatformExpectationSyncStateEntity> syncStates = new HashMap<>();
        final AtomicLong seq = new AtomicLong(1L);
        final PlatformExpectationBindingMapper bindingMapper = mock(PlatformExpectationBindingMapper.class);
        final PlatformExpectationSyncStateMapper syncStateMapper = mock(PlatformExpectationSyncStateMapper.class);

        InMemoryExpectationStore() {
            when(bindingMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(bindings));
            when(bindingMapper.selectById(any())).thenAnswer(inv -> {
                Long id = inv.getArgument(0);
                return bindings.stream().filter(b -> Objects.equals(b.getId(), id)).findFirst().orElse(null);
            });
            when(bindingMapper.insert(any(PlatformExpectationBindingEntity.class))).thenAnswer(inv -> {
                PlatformExpectationBindingEntity e = inv.getArgument(0);
                if (e.getId() == null) e.setId(seq.getAndIncrement());
                bindings.add(e);
                return 1;
            });
            when(bindingMapper.updateById(any(PlatformExpectationBindingEntity.class))).thenAnswer(inv -> {
                PlatformExpectationBindingEntity e = inv.getArgument(0);
                for (int i = 0; i < bindings.size(); i++) {
                    if (Objects.equals(bindings.get(i).getId(), e.getId())) {
                        bindings.set(i, e);
                        return 1;
                    }
                }
                return 0;
            });
            when(syncStateMapper.selectById(any())).thenAnswer(inv -> {
                Object key = inv.getArgument(0);
                return key != null ? syncStates.get(key.toString()) : null;
            });
            when(syncStateMapper.insert(any(PlatformExpectationSyncStateEntity.class))).thenAnswer(inv -> {
                PlatformExpectationSyncStateEntity s = inv.getArgument(0);
                syncStates.put(s.getPlatform(), s);
                return 1;
            });
            when(syncStateMapper.updateById(any(PlatformExpectationSyncStateEntity.class))).thenAnswer(inv -> {
                PlatformExpectationSyncStateEntity s = inv.getArgument(0);
                syncStates.put(s.getPlatform(), s);
                return 1;
            });
        }

        PlatformExpectationBindingEntity findByExpectId(String expectId) {
            return bindings.stream().filter(b -> expectId.equals(b.getExpectId())).findFirst().orElse(null);
        }
    }
}
