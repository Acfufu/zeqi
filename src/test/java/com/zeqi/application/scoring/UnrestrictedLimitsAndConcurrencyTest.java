package com.zeqi.application.scoring;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.zeqi.application.entity.BossConfigEntity;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.mapper.ConfigMapper;
import com.zeqi.application.notification.dto.NotificationModels.NotificationPolicyDto;
import com.zeqi.application.notification.service.NotificationDispatchService;
import com.zeqi.application.scoring.dto.M3DecisionModels.OfferCompareRequest;
import com.zeqi.application.scoring.dto.M3DecisionModels.OfferJobRef;
import com.zeqi.application.scoring.dto.Phase3Models.AiAdvisorPolicyDto;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobEvaluationEntity;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.mapper.CompanyResearchCacheMapper;
import com.zeqi.application.scoring.mapper.JobAnalysisTaskMapper;
import com.zeqi.application.scoring.mapper.JobEvaluationMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformCapabilities;
import com.zeqi.application.scoring.platform.PlatformJobAdapter;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.scoring.service.AiAdvisorService;
import com.zeqi.application.scoring.service.AiDeepAnalysisService;
import com.zeqi.application.scoring.service.CompanyResearchService;
import com.zeqi.application.scoring.service.JobAnalysisQueueService;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.scoring.service.OfferDecisionService;
import com.zeqi.application.scoring.service.ScoringSchemaInitializer;
import com.zeqi.application.scoring.service.WebSearchService;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.ConfigService;
import com.zeqi.application.soe.dto.SoeModels;
import com.zeqi.application.soe.entity.SoeConfigEntity;
import com.zeqi.application.soe.mapper.SoeConfigMapper;
import com.zeqi.application.soe.service.SoeService;
import com.zeqi.application.wpin.dto.WpinModels.WpinConfigDto;
import com.zeqi.application.wpin.entity.WpinConfigEntity;
import com.zeqi.application.wpin.mapper.WpinConfigMapper;
import com.zeqi.application.wpin.service.WpinService;
import com.zeqi.worker.utils.CollectionLimitPolicy;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证本地资源无上限策略、AI 研判可调并发、公司背调并发去重及外站安全上限二次确认解锁机制。
 */
class UnrestrictedLimitsAndConcurrencyTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void resetGlobalPolicyFlag() {
        CollectionLimitPolicy.setUnrestrictedPlatformLimitsEnabled(false);
    }

    private SqlSessionTemplate createSqliteSession(String dbName) throws Exception {
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + tempDir.resolve(dbName));
        new ScoringSchemaInitializer(ds).ensureSchema();
        MybatisConfiguration cfg = new MybatisConfiguration();
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(JobEvaluationMapper.class);
        cfg.addMapper(JobAnalysisTaskMapper.class);
        cfg.addMapper(CompanyResearchCacheMapper.class);
        cfg.addMapper(ConfigMapper.class);
        cfg.setEnvironment(new Environment("test", new SpringManagedTransactionFactory(), ds));
        return new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(cfg));
    }

    private ConfigService configService(SqlSessionTemplate sql) {
        var dataSource = sql.getSqlSessionFactory().getConfiguration().getEnvironment().getDataSource();
        new JdbcTemplate(dataSource).execute("""
                CREATE TABLE config (
                    id INTEGER PRIMARY KEY, config_key TEXT UNIQUE, config_value TEXT,
                    config_type TEXT, category TEXT, description TEXT, created_at TEXT, updated_at TEXT
                )
                """);
        var service = new ConfigService(sql.getMapper(ConfigMapper.class), null, null, null, null);
        ReflectionTestUtils.setField(service, "transactionManager", new DataSourceTransactionManager(dataSource));
        return service;
    }

    @Test
    void aiAdvisorSupportsUnlimitedAndCustomDailyLimitsOverFiftyWithoutTruncation() throws Exception {
        SqlSessionTemplate sql = createSqliteSession("advisor-unlimited.db");
        JobEvaluationMapper evalMapper = sql.getMapper(JobEvaluationMapper.class);
        JobAnalysisTaskMapper taskMapper = sql.getMapper(JobAnalysisTaskMapper.class);

        ConfigService configService = configService(sql);

        List<BossJobDataEntity> jobs = new ArrayList<>();
        Map<Long, BossJobDataEntity> jobById = new HashMap<>();
        for (long i = 1; i <= 65; i++) {
            BossJobDataEntity job = new BossJobDataEntity();
            job.setId(i);
            job.setEncryptId("enc_" + i);
            job.setCompanyName("测试公司" + i);
            job.setJobName("Java研发" + i);
            job.setDeliveryStatus("未投递");
            job.setObservationStatus(BossService.OBS_ACTIVE);
            jobs.add(job);
            jobById.put(i, job);

            JobEvaluationEntity eval = new JobEvaluationEntity();
            eval.setPlatform(ScoringModels.PLATFORM_BOSS);
            eval.setJobKey(BossService.buildBossJobKey(job));
            eval.setTrackId(1L);
            eval.setEvalStage(ScoringModels.STAGE_PRE_SCREEN);
            eval.setGrade("S");
            eval.setTotalScore(90.0);
            eval.setCreatedAt(LocalDateTime.now());
            eval.setUpdatedAt(LocalDateTime.now());
            evalMapper.insert(eval);
        }

        BossService bossService = mock(BossService.class);
        when(bossService.listAllBossJobs()).thenReturn(jobs);
        when(bossService.getBossJobById(anyLong())).thenAnswer(inv -> jobById.get(inv.getArgument(0)));
        when(bossService.getBlackCompanies()).thenReturn(Set.of());
        when(bossService.getBlackJobs()).thenReturn(Set.of());
        when(bossService.getBlackRecruiters()).thenReturn(Set.of());

        AiDeepAnalysisService deepService = mock(AiDeepAnalysisService.class);
        when(deepService.isAiConfigured()).thenReturn(true);

        JobAnalysisQueueService queueService = new JobAnalysisQueueService(taskMapper, bossService, null, deepService);
        queueService.setAutoDispatchForTesting(false);
        AiAdvisorService advisorService = new AiAdvisorService(
                configService, bossService, evalMapper, queueService, deepService, null);

        // 1. 支持自定义高额上限（> 50）与并发数
        AiAdvisorPolicyDto savedHigh = advisorService.savePolicy(AiAdvisorPolicyDto.builder()
                .autoEnabled(true)
                .autoGrades(List.of("S", "A"))
                .dailyLimit(120)
                .concurrency(6)
                .onlyUndelivered(true)
                .build());
        assertEquals(120, savedHigh.getDailyLimit());
        assertEquals(6, savedHigh.getConcurrency());
        assertEquals(6, queueService.getConcurrency());

        // 2. 支持设为 0（不限），且一次性入队 65 个待分析岗位不被旧 50 上限截断
        AiAdvisorPolicyDto savedUnlimited = advisorService.savePolicy(AiAdvisorPolicyDto.builder()
                .autoEnabled(true)
                .autoGrades(List.of("S", "A"))
                .dailyLimit(0)
                .concurrency(4)
                .onlyUndelivered(true)
                .build());
        assertEquals(0, savedUnlimited.getDailyLimit());
        assertEquals(4, savedUnlimited.getConcurrency());

        Map<String, Object> enqueueResp = advisorService.enqueueEligibleJobs(false, null);
        assertEquals(true, enqueueResp.get("success"));
        assertEquals(65, enqueueResp.get("queuedCount"));
        assertTrue(String.valueOf(enqueueResp.get("message")).contains("今日额度不限"));

        // 3. 队列最近任务列表放宽至 500（不再截断在 100）
        assertEquals(65, queueService.listRecentTasks(200).size());

        var invalidLimit = advisorService.savePolicy(AiAdvisorPolicyDto.builder()
                .autoEnabled(true).dailyLimit(-1).build());
        assertEquals(10, invalidLimit.getDailyLimit());
        assertEquals(10, AiAdvisorService.parseDailyLimit("-12"));
        assertEquals(4, invalidLimit.getConcurrency(), "未提交并发设置时保留现有值");
        assertEquals(4, queueService.getConcurrency());
    }

    @Test
    void laterEnqueuedJobUsesAnIdleWorkerWhileFirstJobIsRunning() throws Exception {
        SqlSessionTemplate sql = createSqliteSession("queue-concurrency.db");
        JobAnalysisTaskMapper taskMapper = sql.getMapper(JobAnalysisTaskMapper.class);

        Map<Long, BossJobDataEntity> jobs = new HashMap<>();
        for (long i = 1; i <= 3; i++) {
            BossJobDataEntity job = new BossJobDataEntity();
            job.setId(i);
            job.setEncryptId("c_enc_" + i);
            job.setCompanyName("并行公司" + i);
            job.setJobName("工程师" + i);
            jobs.put(i, job);
        }

        BossService bossService = mock(BossService.class);
        when(bossService.getBossJobById(anyLong())).thenAnswer(inv -> jobs.get(inv.getArgument(0)));

        CompanyResearchService researchService = mock(CompanyResearchService.class);
        when(researchService.getOrResearchCompany(anyString(), any(), any(), anyBoolean()))
                .thenReturn(null);

        CountDownLatch firstRunning = new CountDownLatch(1);
        CountDownLatch bothRunning = new CountDownLatch(2);
        CountDownLatch releaseWorkers = new CountDownLatch(1);
        CountDownLatch allDone = new CountDownLatch(3);
        AtomicInteger maxInFlight = new AtomicInteger(0);
        AtomicInteger currentInFlight = new AtomicInteger(0);

        AiDeepAnalysisService deepService = mock(AiDeepAnalysisService.class);
        when(deepService.isAiConfigured()).thenReturn(true);
        when(deepService.analyzeJob(anyString(), any(), any(), any(), anyLong())).thenAnswer(inv -> {
            int inFlight = currentInFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(inFlight, Math::max);
            firstRunning.countDown();
            bothRunning.countDown();
            releaseWorkers.await(15, TimeUnit.SECONDS);
            Runnable markDone = inv.getArgument(3);
            if (markDone != null) markDone.run();
            currentInFlight.decrementAndGet();
            allDone.countDown();
            JobEvaluationEntity eval = new JobEvaluationEntity();
            eval.setTotalScore(88.0);
            eval.setGrade("A");
            return eval;
        });

        JobAnalysisQueueService queueService = new JobAnalysisQueueService(taskMapper, bossService, researchService, deepService);
        queueService.setConcurrency(2);
        try {
            assertEquals(1, queueService.enqueueBossJobs(List.of(1L), false).queuedTasks().size());
            assertTrue(firstRunning.await(5, TimeUnit.SECONDS));
            assertEquals(1, queueService.enqueueBossJobs(List.of(2L), false).queuedTasks().size());
            assertTrue(bothRunning.await(4, TimeUnit.SECONDS), "首个任务阻塞时，后入队的单个任务应使用空闲槽");
            assertEquals(1, queueService.enqueueBossJobs(List.of(3L), false).queuedTasks().size());
            releaseWorkers.countDown();
            assertTrue(allDone.await(5, TimeUnit.SECONDS), "全部 3 个任务应在超时内完成");
            assertEquals(2, maxInFlight.get());
            assertEquals(3, queueService.getQueueSummary().getDone());
        } finally {
            releaseWorkers.countDown();
            queueService.onShutdown();
        }
    }

    private WebSearchService successfulSearch(AtomicInteger searchCalls) throws Exception {
        WebSearchService searchService = mock(WebSearchService.class);
        when(searchService.isConfigured()).thenReturn(true);
        when(searchService.getConfiguredProvider()).thenReturn(WebSearchService.PROVIDER_BOCHA);

        when(searchService.search(anyString(), anyInt())).thenAnswer(inv -> {
            searchCalls.incrementAndGet();
            Thread.sleep(80);
            return List.of(new WebSearchService.SearchHit(
                    "星辰科技公司介绍",
                    "https://example.com/company-profile",
                    "星辰科技成立于2020年，主营智能软件研发。",
                    "2026-01-01",
                    "示例网",
                    inv.getArgument(0)
            ));
        });
        return searchService;
    }

    @Test
    void companyResearchDeduplicatesConcurrentLookupsForSameCompany() throws Exception {
        SqlSessionTemplate sql = createSqliteSession("research-dedup.db");
        CompanyResearchCacheMapper cacheMapper = sql.getMapper(CompanyResearchCacheMapper.class);
        JobEvaluationMapper evalMapper = sql.getMapper(JobEvaluationMapper.class);
        AtomicInteger searchCalls = new AtomicInteger();
        var searchService = successfulSearch(searchCalls);
        CompanyResearchService researchService = new CompanyResearchService(cacheMapper, evalMapper, searchService);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            List<Future<CompanyResearchService.CompanyResearchContext>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String name = i % 2 == 0 ? "星辰科技有限公司" : "星辰科技";
                String industry = i % 2 == 0 ? "软件" : "";
                futures.add(pool.submit(() -> {
                    startGate.await(5, TimeUnit.SECONDS);
                    return researchService.getOrResearchCompany(name, industry, "杭州市", false);
                }));
            }
            startGate.countDown();

            int cacheHits = 0;
            for (var f : futures) {
                var ctx = f.get(10, TimeUnit.SECONDS);
                assertNotNull(ctx);
                assertTrue(ctx.webSearchEnabled());
                if (ctx.fromCache()) cacheHits++;
            }
            // 单次外置检索有 3 条查询；4 个并发线程合并后总共只应触发 1 轮（3 次 search），其余 3 个线程命中缓存
            assertEquals(3, searchCalls.get(), "4 个并发请求同一公司时，只应执行 1 轮联网检索");
            assertEquals(3, cacheHits, "其余 3 个并发线程应直接复用刚刚写入的缓存");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void forcedBatchUsesOneFreshCompanyCacheVersionForConcurrentJobs() throws Exception {
        SqlSessionTemplate sql = createSqliteSession("forced-research.db");
        AtomicInteger searchCalls = new AtomicInteger();
        var research = new CompanyResearchService(sql.getMapper(CompanyResearchCacheMapper.class),
                sql.getMapper(JobEvaluationMapper.class), successfulSearch(searchCalls));
        assertEquals(1, research.getOrResearchCompany("星辰科技有限公司", "软件", "杭州", false).cacheVersion());

        BossService bossService = mock(BossService.class);
        when(bossService.getBossJobById(anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(0);
            BossJobDataEntity job = new BossJobDataEntity();
            job.setId(id);
            job.setEncryptId("forced_" + id);
            job.setCompanyName("星辰科技有限公司");
            job.setIndustry("软件");
            job.setLocation("杭州");
            job.setJobName("工程师" + id);
            return job;
        });
        AiDeepAnalysisService deep = mock(AiDeepAnalysisService.class);
        when(deep.isAiConfigured()).thenReturn(true);
        List<Integer> usedVersions = new CopyOnWriteArrayList<>();
        CountDownLatch analyzing = new CountDownLatch(2);
        CountDownLatch releaseReports = new CountDownLatch(1);
        CountDownLatch saved = new CountDownLatch(2);
        when(deep.analyzeJob(anyString(), any(), any(), any(), anyLong())).thenAnswer(inv -> {
            CompanyResearchService.CompanyResearchContext context = inv.getArgument(2);
            usedVersions.add(context.cacheVersion());
            analyzing.countDown();
            releaseReports.await(15, TimeUnit.SECONDS);
            Runnable writeReport = inv.getArgument(3);
            writeReport.run();
            saved.countDown();
            return new JobEvaluationEntity();
        });
        var queue = new JobAnalysisQueueService(sql.getMapper(JobAnalysisTaskMapper.class), bossService, research, deep);
        queue.setConcurrency(2);
        try {
            assertEquals(2, queue.enqueueBossJobs(List.of(1L, 2L), true).queuedTasks().size());
            assertTrue(analyzing.await(10, TimeUnit.SECONDS));
            assertEquals(List.of(2, 2), usedVersions);
            assertEquals(6, searchCalls.get(), "含入队前缓存，共执行两轮联网检索");
            releaseReports.countDown();
            assertTrue(saved.await(5, TimeUnit.SECONDS));
            assertEquals(2, queue.getQueueSummary().getDone());
        } finally {
            releaseReports.countDown();
            queue.onShutdown();
        }
    }

    @Test
    void platformModeDoesNotPublishOrKeepPartialAcknowledgmentWhenWriteFails() throws Exception {
        var sql = createSqliteSession("platform-mode-write-failure.db");
        var service = configService(sql);
        var dataSource = sql.getSqlSessionFactory().getConfiguration().getEnvironment().getDataSource();
        new JdbcTemplate(dataSource).execute("""
                CREATE TRIGGER reject_platform_mode BEFORE INSERT ON config
                WHEN NEW.config_key = 'UNRESTRICTED_PLATFORM_LIMITS'
                BEGIN SELECT RAISE(ABORT, 'test write failure'); END
                """);
        assertThrows(RuntimeException.class, () -> service.updatePlatformLimitsMode(true, true));
        assertFalse(CollectionLimitPolicy.isUnrestrictedPlatformLimitsEnabled());
        assertNull(service.getConfigValue(CollectionLimitPolicy.CFG_UNRESTRICTED_PLATFORM_LIMITS_ACK_AT));
    }

    @Test
    void notificationAndOfferCompareAndWaterlineRelaxLocalCaps() {
        // 1. 推送策略支持 0（不限）与高自定义值，简报时段与前端的两个输入对齐
        NotificationPolicyDto raw = NotificationPolicyDto.builder()
                .instantDailyMaxBatches(0)
                .instantMaxPerScan(0)
                .digestTopN(0)
                .digestTimes(List.of("09:00", "13:00", "18:00", "21:00"))
                .build();
        NotificationPolicyDto sanitized = NotificationDispatchService.sanitizePolicy(raw);
        assertEquals(0, sanitized.getInstantDailyMaxBatches());
        assertEquals(0, sanitized.getInstantMaxPerScan());
        assertEquals(0, sanitized.getDigestTopN());
        assertEquals(List.of("09:00", "13:00"), sanitized.getDigestTimes());

        NotificationPolicyDto large = NotificationPolicyDto.builder()
                .instantDailyMaxBatches(200)
                .instantMaxPerScan(80)
                .digestTopN(50)
                .build();
        NotificationPolicyDto sanitizedLarge = NotificationDispatchService.sanitizePolicy(large);
        assertEquals(200, sanitizedLarge.getInstantDailyMaxBatches());
        assertEquals(80, sanitizedLarge.getInstantMaxPerScan());
        assertEquals(50, sanitizedLarge.getDigestTopN());

        // 2. 多 Offer 横向对比不再受 5 个硬上限限制（测试 7 个岗位同屏对比）
        List<CanonicalJob> mockJobs = new ArrayList<>();
        List<OfferJobRef> refs = new ArrayList<>();
        for (long i = 1; i <= 7; i++) {
            mockJobs.add(CanonicalJob.builder()
                    .platform(ScoringModels.PLATFORM_BOSS)
                    .id(i)
                    .jobKey("boss_k_" + i)
                    .companyName("公司" + i)
                    .jobName("岗位" + i)
                    .salary((15 + i) + "-" + (22 + i) + "K")
                    .location("杭州")
                    .build());
            refs.add(OfferJobRef.builder().platform("boss").jobId(i).trackId(1L).build());
        }
        PlatformJobAdapter adapter = mock(PlatformJobAdapter.class);
        when(adapter.platform()).thenReturn(ScoringModels.PLATFORM_BOSS);
        when(adapter.capabilities()).thenReturn(PlatformCapabilities.builder().platform("boss").displayName("Boss直聘").build());
        when(adapter.listAllJobs()).thenReturn(mockJobs);
        when(adapter.getJobById(anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(0);
            return mockJobs.stream().filter(j -> j.getId() == id).findFirst().orElse(null);
        });
        OfferDecisionService offerService = new OfferDecisionService(null, null, null, null);
        offerService.setAdapterRegistry(new PlatformJobAdapterRegistry(List.of(adapter)));
        var cmp = offerService.compareOffers(OfferCompareRequest.builder().items(refs).useAi(false).build());
        assertEquals(7, cmp.getItems().size());

        // 3. 岗位池水位闸不再封顶 500
        assertEquals(1200, CollectionLimitPolicy.clampPendingQueueLimit(1200));
        assertEquals(900, CollectionLimitPolicy.clampPendingQueueResumeLimit(900, 1200));
    }

    @Test
    void externalPlatformLimitUnlockRequiresRiskAckAndWorksAcrossPlatforms() throws Exception {
        ConfigService configService = configService(createSqliteSession("platform-limits.db"));

        // 默认锁定状态：严格维持原有防风控安全硬上限
        assertFalse(CollectionLimitPolicy.isUnrestrictedPlatformLimitsEnabled());
        assertEquals(150, CollectionLimitPolicy.clampMonitorMaxScan(600));
        assertEquals(300, CollectionLimitPolicy.clampFullMaxScan(1200));
        assertEquals(300, CollectionLimitPolicy.clampDailyDetailLimit(1000, false));
        assertEquals(100, CollectionLimitPolicy.clampDailyDeliverLimit(500));
        assertEquals(30, CollectionLimitPolicy.clampManualBatchDeliverLimit(80));

        // 开启解锁必须显式确认风险
        assertThrows(IllegalArgumentException.class,
                () -> configService.updatePlatformLimitsMode(true, false));
        assertThrows(IllegalArgumentException.class,
                () -> configService.updateConfig(CollectionLimitPolicy.CFG_UNRESTRICTED_PLATFORM_LIMITS, "1"));
        assertThrows(IllegalArgumentException.class,
                () -> configService.batchUpdateConfigs(Map.of(
                        CollectionLimitPolicy.CFG_UNRESTRICTED_PLATFORM_LIMITS_ACK_AT, "2026-12-09T10:00:00")));
        assertThrows(IllegalArgumentException.class,
                () -> configService.updateConfig(AiAdvisorService.CFG_CONCURRENCY, "8"));
        assertEquals(Boolean.FALSE, configService.getPlatformLimitsMode().get("unrestricted"));
        assertFalse(CollectionLimitPolicy.isUnrestrictedPlatformLimitsEnabled());

        // 显式确认后解锁：四平台、外聘网、央国企上限同步放开
        Map<String, Object> unlocked = configService.updatePlatformLimitsMode(true, true);
        assertEquals(Boolean.TRUE, unlocked.get("unrestricted"));
        assertNotNull(unlocked.get("acknowledgedAt"));
        assertTrue(CollectionLimitPolicy.isUnrestrictedPlatformLimitsEnabled());
        CollectionLimitPolicy.setUnrestrictedPlatformLimitsEnabled(false);
        assertEquals(unlocked, configService.getPlatformLimitsMode());
        assertFalse(CollectionLimitPolicy.isUnrestrictedPlatformLimitsEnabled(), "读取模式不发布运行状态");
        configService.syncRuntimePolicyFlags();
        assertTrue(CollectionLimitPolicy.isUnrestrictedPlatformLimitsEnabled());

        BossConfigEntity boss = new BossConfigEntity();
        boss.setMonitorMaxScan(600);
        boss.setFullMaxScan(2500);
        boss.setMonitorDailyDetailLimit(1000);
        boss.setMonitorDetailClickLimit(400);
        boss.setFullDetailClickLimit(900);
        boss.setDailyGreetLimit(500);
        boss.setManualBatchDeliverLimit(120);
        BossService.sanitizeBossCollectionLimits(boss, null);
        assertEquals(600, boss.getMonitorMaxScan());
        assertEquals(2500, boss.getFullMaxScan());
        assertEquals(1000, boss.getMonitorDailyDetailLimit());
        assertEquals(400, boss.getMonitorDetailClickLimit());
        assertEquals(900, boss.getFullDetailClickLimit());
        assertEquals(500, boss.getDailyGreetLimit());
        assertEquals(120, boss.getManualBatchDeliverLimit());

        // 验证多轨配额切分在超大上限下不溢出
        JobTrackEntity t1 = new JobTrackEntity();
        t1.setId(1L);
        t1.setQuotaWeight(3);
        JobTrackEntity t2 = new JobTrackEntity();
        t2.setId(2L);
        t2.setQuotaWeight(2);
        Map<Long, Integer> split = JobTrackService.allocateFairBudgets(List.of(t1, t2), CollectionLimitPolicy.UNRESTRICTED_MAX_VALUE);
        assertEquals(CollectionLimitPolicy.UNRESTRICTED_MAX_VALUE, split.get(1L) + split.get(2L));

        // 外聘网解锁后支持 >30 地区与 >300 扫描上限
        WpinConfigMapper wpinMapper = mock(WpinConfigMapper.class);
        AtomicReference<WpinConfigEntity> wpinStored = new AtomicReference<>();
        when(wpinMapper.selectById(WpinService.CONFIG_ROW_ID)).thenAnswer(c -> wpinStored.get());
        when(wpinMapper.insert(any(WpinConfigEntity.class))).thenAnswer(c -> {
            wpinStored.set(c.getArgument(0));
            return 1;
        });
        WpinService wpinService = new WpinService(null, wpinMapper, null);
        List<String> regions40 = IntStream.rangeClosed(1, 40).mapToObj(i -> "地区" + i).toList();
        List<String> keywords16 = IntStream.rangeClosed(1, 16).mapToObj(i -> "关键词" + i).toList();
        WpinConfigDto wpinSaved = wpinService.saveConfig(WpinConfigDto.builder()
                .targetRegions(regions40)
                .keywords(keywords16)
                .monitorMaxScan(500)
                .fullMaxScan(1500)
                .dailyDetailBudget(800)
                .detailBudgetPerRun(300)
                .manualBatchDeliverLimit(80)
                .build());
        assertEquals(40, wpinSaved.getTargetRegions().size());
        assertEquals(500, wpinSaved.getMonitorMaxScan());
        assertEquals(1500, wpinSaved.getFullMaxScan());
        assertEquals(800, wpinSaved.getDailyDetailBudget());
        assertEquals(80, wpinSaved.getManualBatchDeliverLimit());

        // 央国企解锁后允许高于默认 400/500 上限，且读回生效值同步受限额模式控制
        SoeConfigMapper soeMapper = mock(SoeConfigMapper.class);
        AtomicReference<SoeConfigEntity> soeStored = new AtomicReference<>();
        when(soeMapper.selectById(1L)).thenAnswer(c -> soeStored.get());
        when(soeMapper.insert(any(SoeConfigEntity.class))).thenAnswer(c -> {
            soeStored.set(c.getArgument(0));
            return 1;
        });
        when(soeMapper.updateById(any(SoeConfigEntity.class))).thenAnswer(c -> {
            soeStored.set(c.getArgument(0));
            return 1;
        });
        SoeService soeService = new SoeService(soeMapper, null, null);
        SoeModels.SoeConfigDto soeSaved = soeService.saveConfig(SoeModels.SoeConfigDto.builder()
                .iguopinMaxScanPerCity(1000)
                .iguopinMaxScanPerKeyword(600)
                .ncssMaxScanPerCity(500)
                .atsMaxJobsPerSource(2000)
                .build());
        assertEquals(1000, soeSaved.getIguopinMaxScanPerCity());
        assertEquals(600, soeSaved.getIguopinMaxScanPerKeyword());
        assertEquals(500, soeSaved.getNcssMaxScanPerCity());
        assertEquals(2000, soeSaved.getAtsMaxJobsPerSource());
        SoeModels.SoeConfigDto soeLoadedUnlocked = soeService.getConfig();
        assertEquals(1000, soeLoadedUnlocked.getIguopinMaxScanPerCity());
        assertEquals(600, soeLoadedUnlocked.getIguopinMaxScanPerKeyword());
        assertEquals(500, soeLoadedUnlocked.getNcssMaxScanPerCity());
        assertEquals(2000, soeLoadedUnlocked.getAtsMaxJobsPerSource());

        // 恢复默认安全上限后立即重新生效保护
        Map<String, Object> relocked = configService.updatePlatformLimitsMode(false, false);
        assertEquals(Boolean.FALSE, relocked.get("unrestricted"));
        assertFalse(CollectionLimitPolicy.isUnrestrictedPlatformLimitsEnabled());
        assertEquals(150, CollectionLimitPolicy.clampMonitorMaxScan(600));
        assertEquals(30, CollectionLimitPolicy.clampManualBatchDeliverLimit(120));
        SoeModels.SoeConfigDto soeLoadedLocked = soeService.getConfig();
        assertEquals(400, soeLoadedLocked.getIguopinMaxScanPerCity());
        assertEquals(200, soeLoadedLocked.getIguopinMaxScanPerKeyword());
        assertEquals(200, soeLoadedLocked.getNcssMaxScanPerCity());
        assertEquals(500, soeLoadedLocked.getAtsMaxJobsPerSource());
        var restrictedWpin = wpinService.getConfig();
        assertEquals(regions40.subList(0, 30), restrictedWpin.getTargetRegions());
        assertEquals(keywords16.subList(0, 12), restrictedWpin.getKeywords());
        restrictedWpin.setMonitorIntervalMinutes(180);
        restrictedWpin.setTargetRegions(regions40); // 保护切换时，旧页面可能暂时仍持有完整列表。
        assertEquals(180, wpinService.saveConfig(restrictedWpin).getMonitorIntervalMinutes());
        configService.updatePlatformLimitsMode(true, true);
        assertEquals(regions40, wpinService.getConfig().getTargetRegions());
        assertEquals(keywords16, wpinService.getConfig().getKeywords());
        SoeModels.SoeConfigDto soeLoadedReunlocked = soeService.getConfig();
        assertEquals(1000, soeLoadedReunlocked.getIguopinMaxScanPerCity());
        assertEquals(2000, soeLoadedReunlocked.getAtsMaxJobsPerSource());
    }
}
