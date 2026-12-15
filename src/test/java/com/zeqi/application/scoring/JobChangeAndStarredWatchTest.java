package com.zeqi.application.scoring;

import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.entity.Job51Entity;
import com.zeqi.application.entity.LiepinEntity;
import com.zeqi.application.entity.ZhilianJobDataEntity;
import com.zeqi.application.mapper.ZhilianJobDataMapper;
import com.zeqi.application.scoring.dto.ExploreSearchModels;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.UserStarredJobEntity;
import com.zeqi.application.scoring.mapper.UserStarredJobMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformCapabilities;
import com.zeqi.application.scoring.platform.PlatformJobAdapter;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.scoring.service.JobChangeLogService;
import com.zeqi.application.scoring.service.ScoringSchemaInitializer;
import com.zeqi.application.scoring.service.StarredJobService;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.ZhilianService;
import com.zeqi.worker.job51.Job51;
import com.zeqi.worker.liepin.Liepin;
import com.zeqi.worker.zhilian.ZhiLian;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 第 2 轮增强测试：JD 改写可读增删要点 Diff、星标收藏页异动汇总与排序、以及商业平台星标老岗冷却优先盯防。
 */
class JobChangeAndStarredWatchTest {

    @Test
    void jdReadableDiffExtractsAddedRemovedAndDigitChangesAndIgnoresWhitespaceOnly() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 15, 15, 0);
        BossJobDataEntity before = new BossJobDataEntity();
        before.setId(10L);
        before.setEncryptId("jd_e1");
        before.setEncryptUserId("jd_u1");
        before.setCompanyName("天青科技");
        before.setJobName("后端架构师");
        before.setJobDescription("""
                岗位职责：
                1. 负责核心微服务系统设计与高并发稳定性治理。
                2. 参与跨团队技术架构评审与代码规范建设。
                任职要求：
                1. 本科及以上学历，5年以上 Java 后端研发经验。
                2. 熟悉 Spring Boot、MySQL、Redis 与消息队列。
                3. 需持有高级系统架构设计师证书。
                """);

        // 1. 仅排版空白变化 -> 绝不误报 JD_UPDATED
        BossJobDataEntity formatOnly = new BossJobDataEntity();
        formatOnly.setId(10L);
        formatOnly.setEncryptId("jd_e1");
        formatOnly.setEncryptUserId("jd_u1");
        formatOnly.setCompanyName("天青科技");
        formatOnly.setJobName("后端架构师");
        formatOnly.setJobDescription(before.getJobDescription().replace("\n", "   \n\n  "));
        assertTrue(JobChangeLogService.computeBossDiffs(before, formatOnly, now).isEmpty());

        // 2. 实质改写（年限放宽 + 新增 RAG/出差 + 移除证书要求）-> 提取可读增删要点
        BossJobDataEntity after = new BossJobDataEntity();
        after.setId(10L);
        after.setEncryptId("jd_e1");
        after.setEncryptUserId("jd_u1");
        after.setCompanyName("天青科技");
        after.setJobName("后端架构师");
        after.setJobDescription("""
                岗位职责：
                1. 负责核心微服务系统设计与高并发稳定性治理。
                2. 参与跨团队技术架构评审与代码规范建设。
                任职要求：
                1. 本科及以上学历，3年以上 Java 后端研发经验。
                2. 熟悉 Spring Boot、MySQL、Redis 与消息队列。
                3. 熟悉大模型 RAG 应用落地，能接受短期出差。
                """);

        var diffs = JobChangeLogService.computeBossDiffs(before, after, now);
        var jdChange = diffs.stream()
                .filter(c -> JobChangeLogService.TYPE_JD_UPDATED.equals(c.getChangeType()))
                .findFirst().orElseThrow();
        assertTrue(jdChange.getSummary().contains("新增"), "摘要应包含新增要点: " + jdChange.getSummary());
        assertTrue(jdChange.getSummary().contains("移除"), "摘要应包含移除要点: " + jdChange.getSummary());
        assertTrue(jdChange.getNewValue().startsWith("新增："), "newValue 应存储新增要点: " + jdChange.getNewValue());
        assertTrue(jdChange.getNewValue().contains("3年以上"), "数字年限改动应识别为新增要点: " + jdChange.getNewValue());
        assertTrue(jdChange.getNewValue().contains("RAG"), "新增要求应被提取: " + jdChange.getNewValue());
        assertTrue(jdChange.getOldValue().startsWith("移除："), "oldValue 应存储移除要点: " + jdChange.getOldValue());
        assertTrue(jdChange.getOldValue().contains("5年以上"), "旧年限应识别为移除要点: " + jdChange.getOldValue());
    }

    @Test
    void starredJobServiceAttachesRecentChangesStaleFlagAndSortsByChanges(@TempDir Path dir) {
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dir.resolve("star-changes.db") + "?busy_timeout=500&journal_mode=WAL");
        new ScoringSchemaInitializer(ds).ensureSchema();

        JobChangeLogService changeLogService = new JobChangeLogService(ds);
        LocalDateTime now = LocalDateTime.now();

        BossJobDataEntity before = new BossJobDataEntity();
        before.setId(1L);
        before.setEncryptId("vip1");
        before.setEncryptUserId("hr1");
        before.setCompanyName("星耀科技");
        before.setJobName("AI工程师");
        before.setSalary("20-25K");
        BossJobDataEntity after = new BossJobDataEntity();
        after.setId(1L);
        after.setEncryptId("vip1");
        after.setEncryptUserId("hr1");
        after.setCompanyName("星耀科技");
        after.setJobName("AI工程师");
        after.setSalary("26-35K");
        changeLogService.detectAndRecordChanges(ScoringModels.PLATFORM_BOSS, before, after, now.minusHours(1));

        UserStarredJobEntity starOldChanged = new UserStarredJobEntity();
        starOldChanged.setId(101L);
        starOldChanged.setPlatform(ScoringModels.PLATFORM_BOSS);
        starOldChanged.setJobKey("vip1:hr1");
        starOldChanged.setSourceRowId(1L);
        starOldChanged.setJobName("AI工程师");
        starOldChanged.setCompanyName("星耀科技");
        starOldChanged.setCreatedAt(now.minusDays(5));

        UserStarredJobEntity starNewerStale = new UserStarredJobEntity();
        starNewerStale.setId(102L);
        starNewerStale.setPlatform(ScoringModels.PLATFORM_BOSS);
        starNewerStale.setJobKey("vip2:hr2");
        starNewerStale.setSourceRowId(2L);
        starNewerStale.setJobName("产品经理");
        starNewerStale.setCompanyName("远航科技");
        starNewerStale.setCreatedAt(now.minusDays(1));

        UserStarredJobMapper starMapper = Mockito.mock(UserStarredJobMapper.class);
        when(starMapper.selectList(any())).thenReturn(List.of(starNewerStale, starOldChanged));

        CanonicalJob job1 = CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_BOSS).id(1L).jobKey("vip1:hr1")
                .companyName("星耀科技").jobName("AI工程师").salary("26-35K")
                .observationStatus(BossService.OBS_ACTIVE).userArchived(0).build();
        CanonicalJob job2 = CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_BOSS).id(2L).jobKey("vip2:hr2")
                .companyName("远航科技").jobName("产品经理").salary("18-24K")
                .observationStatus(BossService.OBS_ACTIVE).userArchived(BossService.ARCHIVE_STALE_FOLDED).build();

        PlatformJobAdapter bossAdapter = new PlatformJobAdapter() {
            @Override public String platform() { return ScoringModels.PLATFORM_BOSS; }
            @Override public PlatformCapabilities capabilities() { return PlatformCapabilities.builder().platform("boss").build(); }
            @Override public List<CanonicalJob> listAllJobs() { return List.of(job1, job2); }
            @Override public CanonicalJob getJobById(Long id) { return Long.valueOf(1L).equals(id) ? job1 : job2; }
            @Override public boolean updateObservationStatus(Long id, String status) { return false; }
            @Override public int refreshObservationStaleness(int warnDays) { return 0; }
            @Override public boolean updateGeoFields(Long id, Double lng, Double lat, String d, String s) { return false; }
            @Override public boolean markDelivered(Long id) { return false; }
        };

        StarredJobService starSvc = new StarredJobService(starMapper);
        starSvc.setAdapterRegistryForTesting(new PlatformJobAdapterRegistry(List.of(bossAdapter)));
        starSvc.setJobChangeLogServiceForTesting(changeLogService);

        List<ExploreSearchModels.StarredJobItemDto> sorted = starSvc.listStarredJobs("boss", null, null, "changes");
        assertEquals(2, sorted.size());
        assertEquals("vip1:hr1", sorted.get(0).getJobKey(), "按近期异动优先排序时，有异动的关注岗应排第一");
        assertTrue(sorted.get(0).isHasRecentChanges());
        assertEquals(1, sorted.get(0).getRecentChanges().size());
        assertEquals(JobChangeLogService.TYPE_SALARY_UP, sorted.get(0).getRecentChanges().getFirst().getChangeType());

        assertEquals("vip2:hr2", sorted.get(1).getJobKey());
        assertTrue(sorted.get(1).isStaleArchived());
        assertTrue(sorted.get(1).isUserArchived());
        assertTrue(sorted.get(1).isPlatformClosed());
    }

    @Test
    void commercialWorkersPrioritizeCooldownDetailRescanForStarredAndFavoritedJobs() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 15, 15, 0);
        LocalDateTime cutoff = now.minusHours(24);

        // 1. 智联：已有完整 JD 的老岗，普通岗不重抓，星标/收藏岗冷却到期后纳入详情盯防，已投递/冷却内/已忽略不抓
        ZhilianJobDataEntity zlNormal = new ZhilianJobDataEntity();
        zlNormal.setId(1L);
        zlNormal.setJobId("zl100");
        zlNormal.setJobLink("https://www.zhaopin.com/jobdetail/zl100.htm");
        zlNormal.setJobDescription("已有完整 JD 正文内容长度足够超过二十字。");
        zlNormal.setDeliveryStatus("未投递");
        zlNormal.setLastDetailFetchedAt(now.minusHours(48));

        assertFalse(ZhiLian.isEligibleForZhilianDetail(zlNormal, false, false, cutoff, Set.of()));
        assertTrue(ZhiLian.isEligibleForZhilianDetail(zlNormal, false, false, cutoff, Set.of("zl100")));
        zlNormal.setLastDetailFetchedAt(now.minusHours(2));
        assertFalse(ZhiLian.isEligibleForZhilianDetail(zlNormal, false, false, cutoff, Set.of("zl100")));
        zlNormal.setLastDetailFetchedAt(now.minusHours(48));
        zlNormal.setDeliveryStatus("已投递");
        assertFalse(ZhiLian.isEligibleForZhilianDetail(zlNormal, false, false, cutoff, Set.of("zl100")));

        // 2. 猎聘：平台收藏岗即使未在 starredKeys 里也自动纳入冷却盯防
        LiepinEntity lpFav = new LiepinEntity();
        lpFav.setJobId(90001L);
        lpFav.setJobLink("https://www.liepin.com/job/90001.shtml");
        lpFav.setJobDescription("已有完整 JD 正文内容长度足够超过二十字。");
        lpFav.setDelivered(0);
        lpFav.setIsPlatformFavorite(1);
        lpFav.setLastDetailFetchedAt(now.minusHours(36));
        assertTrue(Liepin.isEligibleForLiepinDetail(lpFav, false, false, cutoff, Set.of()));
        assertFalse(Liepin.isEligibleForLiepinDetail(lpFav, false, true, cutoff, Set.of()));

        // 3. 51job：星标岗冷却到期后纳入详情盯防
        Job51Entity j51Star = new Job51Entity();
        j51Star.setJobId(88001L);
        j51Star.setJobLink("https://jobs.51job.com/all/88001.html");
        j51Star.setJobDescription("已有完整 JD 正文内容长度足够超过二十字。");
        j51Star.setDelivered(0);
        j51Star.setLastDetailFetchedAt(now.minusHours(36));
        assertFalse(Job51.isEligibleForJob51Detail(j51Star, false, false, cutoff, Set.of()));
        assertTrue(Job51.isEligibleForJob51Detail(j51Star, false, false, cutoff, Set.of("88001")));
    }

    @Test
    void zhilianUpdateDetailFieldsRecordsReadableJdRewriteChange(@TempDir Path dir) {
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dir.resolve("zl-jd-diff.db") + "?busy_timeout=500&journal_mode=WAL");
        new ScoringSchemaInitializer(ds).ensureSchema();
        JobChangeLogService changeLog = new JobChangeLogService(ds);

        ZhilianJobDataEntity stored = new ZhilianJobDataEntity();
        stored.setId(5L);
        stored.setJobId("zl555");
        stored.setCompanyName("明月科技");
        stored.setJobTitle("数据产品经理");
        stored.setJobDescription("1. 负责 BI 报表体系搭建与数据指标定义。\n2. 本科及以上学历，需 5 年以上数据产品经验。");
        AtomicReference<ZhilianJobDataEntity> state = new AtomicReference<>(stored);

        ZhilianJobDataMapper mapper = Mockito.mock(ZhilianJobDataMapper.class);
        when(mapper.selectById(5L)).thenAnswer(inv -> {
            ZhilianJobDataEntity cur = state.get();
            ZhilianJobDataEntity copy = new ZhilianJobDataEntity();
            copy.setId(cur.getId());
            copy.setJobId(cur.getJobId());
            copy.setCompanyName(cur.getCompanyName());
            copy.setJobTitle(cur.getJobTitle());
            copy.setJobDescription(cur.getJobDescription());
            return copy;
        });
        when(mapper.updateById(any(ZhilianJobDataEntity.class))).thenAnswer(inv -> {
            ZhilianJobDataEntity upd = inv.getArgument(0);
            if (upd.getJobDescription() != null) {
                state.get().setJobDescription(upd.getJobDescription());
            }
            return 1;
        });

        ZhilianService svc = new ZhilianService(null, null, mapper, ds);
        try {
            var field = ZhilianService.class.getDeclaredField("jobChangeLogService");
            field.setAccessible(true);
            field.set(svc, changeLog);
        } catch (Exception e) {
            fail(e);
        }

        svc.updateDetailFields(5L,
                "1. 负责 BI 报表体系搭建与数据指标定义。\n2. 本科及以上学历，需 3 年以上数据产品经验。\n3. 有大模型智能问数落地经验优先。",
                null, null, null, null, null);

        var logs = changeLog.loadChangesForJob(ScoringModels.PLATFORM_ZHILIAN, "zl555", 10);
        assertEquals(1, logs.size());
        assertEquals(JobChangeLogService.TYPE_JD_UPDATED, logs.getFirst().getChangeType());
        assertTrue(logs.getFirst().getSummary().contains("智能问数") || logs.getFirst().getNewValue().contains("智能问数"));
    }
}
