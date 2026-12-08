package com.zeqi.application.wpin;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.mapper.JobTrackMapper;
import com.zeqi.application.scoring.service.ScoringSchemaInitializer;
import com.zeqi.application.wpin.dto.WpinModels.WpinConfigDto;
import com.zeqi.worker.manager.PlaywrightManager;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformCapabilities;
import com.zeqi.application.scoring.platform.WpinPlatformJobAdapter;
import com.zeqi.application.scoring.service.PlatformCommSyncService;
import com.zeqi.application.service.PlatformRiskCooldown;
import com.zeqi.application.wpin.entity.WpinJobEntity;
import com.zeqi.application.wpin.mapper.WpinJobMapper;
import com.zeqi.application.wpin.service.WpinService;
import com.zeqi.worker.wpin.WpinCollector;
import com.zeqi.worker.wpin.WpinMonitorScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.sqlite.SQLiteDataSource;
import java.util.function.Function;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class WpinPlatformTest {

    @Test
    void parsesWpinListAndDetailHtmlAndDetectsAliyunWafSlider() {
        String listHtml = """
                <div class="J_jobsList">
                  <div class="td-j-name"><a href="/jobs/jobs-show-88412-.htm">驻越南生产经理</a></div>
                  <div class="td-j-c"><a href="/company/company-show-501-.htm">海辰新能源科技</a></div>
                  <div class="td-j-w">20000以上/月</div>
                  <div class="td-j-d">越南·胡志明</div>
                  <div class="td-j-info">5-10年 | 本科 | 包食宿 | 往返机票</div>
                  <div class="td-j-t">2026-12-08</div>
                </div>
                <div class="J_jobsList">
                  <div class="td-j-name"><a href="/jobs/jobs-show-88413-.htm">驻迪拜大客户销售</a></div>
                  <div class="td-j-c"><a href="/company/company-show-502-.htm">中东云联贸易</a></div>
                  <div class="td-j-w">$3500-5000/月</div>
                  <div class="td-j-d">阿联酋·迪拜</div>
                  <div class="td-j-info">3-5年 | 大专 | 境外保险</div>
                  <div class="td-j-t">2026-12-07</div>
                </div>
                """;
        List<WpinCollector.WpinCardDraft> cards = WpinCollector.parseListPageHtml(listHtml);
        assertEquals(2, cards.size());
        assertEquals("88412", cards.get(0).getExternalJobId());
        assertEquals("驻越南生产经理", cards.get(0).getJobName());
        assertEquals("海辰新能源科技", cards.get(0).getCompanyName());
        assertEquals("20000以上/月", cards.get(0).getSalary());
        assertEquals("越南", cards.get(0).getCountryRegion());
        assertEquals("https://www.wpinjobs.com/jobs/jobs-show-88412-.htm", cards.get(0).getSourceUrl());
        assertTrue(cards.get(0).getWelfareTags().contains("包食宿"));

        assertEquals("88413", cards.get(1).getExternalJobId());
        assertEquals("$3500-5000/月", cards.get(1).getSalary());
        assertEquals("阿联酋", cards.get(1).getCountryRegion());

        String detailHtml = """
                <html><body>
                <div class="wage">20000~30000/月</div>
                <p>工作国家：柬埔寨·金边</p>
                <p>所属行业：新能源制造</p>
                <p>公司规模：500-999人</p>
                <div class="describe_txt">
                  负责海外工厂日常生产排程与质量管理，公司办理正规工签，提供包食宿、境外保险、往返机票报销与带薪回国休假。
                </div>
                </body></html>
                """;
        WpinCollector.WpinDetailDraft detail = WpinCollector.parseDetailPageHtml(detailHtml, "https://www.wpinjobs.com/jobs/jobs-show-88412-.htm");
        assertTrue(detail.getJobDescription().contains("正规工签"));
        assertEquals("柬埔寨", detail.getCountryRegion());
        assertEquals("正规工签", detail.getVisaSupport());
        assertTrue(detail.getWelfareTags().contains("包食宿"));
        assertTrue(detail.getWelfareTags().contains("境外保险"));

        // 阿里云 WAF 滑块页识别
        assertTrue(WpinCollector.isAliyunWafOrSliderPage(
                "https://www.wpinjobs.com/jobs/jobs-show-88412-.htm",
                "访问验证",
                "<script>window.AliyunCaptcha = { scene: 'CF_APP_WAF' };</script>"
        ));
        assertFalse(WpinCollector.isAliyunWafOrSliderPage(
                "https://www.wpinjobs.com/jobs/jobs-show-88412-.htm",
                "驻越南生产经理_外聘网",
                detailHtml
        ));
    }

    @Test
    void adapterCapabilitiesIsolationAndRescanPreservesUpdatedAt() throws Exception {
        WpinPlatformJobAdapter adapter = new WpinPlatformJobAdapter(null, null);
        PlatformCapabilities cap = adapter.capabilities();
        assertEquals(ScoringModels.PLATFORM_WPIN, cap.getPlatform());
        assertEquals(PlatformCapabilities.DELIVERY_EXTERNAL_LINK_ONLY, cap.getDeliveryMode());
        assertFalse(cap.isRequiresLogin());
        assertFalse(cap.isSupportsExpectationsSync());
        assertTrue(cap.isOverseas());
        assertTrue(cap.isOptInByDefault());

        // 严格隔离：wpin 严禁进入沟通同步四平台列表
        assertFalse(PlatformCommSyncService.ALL_PLATFORMS.contains(ScoringModels.PLATFORM_WPIN));

        // 复扫老岗严禁修改 updated_at
        WpinJobMapper mapper = mock(WpinJobMapper.class);
        LocalDateTime originalUpdatedAt = LocalDateTime.of(2026, 12, 1, 9, 0);
        WpinJobEntity existing = new WpinJobEntity();
        existing.setId(7L);
        existing.setJobKey("wpin:88412");
        existing.setExternalJobId("88412");
        existing.setJobName("驻越南生产经理");
        existing.setCompanyName("海辰新能源");
        existing.setSeenCount(2);
        existing.setUpdatedAt(originalUpdatedAt);
        when(mapper.selectOne(any())).thenReturn(existing);
        when(mapper.update(isNull(), any())).thenReturn(1);

        WpinService service = new WpinService(mapper, null, null);
        WpinJobEntity incoming = new WpinJobEntity();
        incoming.setExternalJobId("88412");
        incoming.setJobName("驻越南生产经理");
        incoming.setCompanyName("海辰新能源");
        incoming.setLocation("越南·胡志明");
        incoming.setSalary("20000以上/月");

        WpinService.UpsertOutcome outcome = service.upsertJob(incoming, false, List.of(1L), "生产经理");
        assertFalse(outcome.insertedNew());
        assertEquals(3, outcome.entity().getSeenCount());
        assertEquals(originalUpdatedAt, outcome.entity().getUpdatedAt(), "复扫老岗绝不能修改 updated_at");

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<WpinJobEntity>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertNotNull(sqlSet);
        assertFalse(sqlSet.contains("updated_at"), "SQL UPDATE 子句绝不能包含 updated_at: " + sqlSet);

        // REL-01 模板库白名单审计：4 张新增个人业务表绝不能在 BuildCleanTemplateDb 保留白名单中
        String buildCleanSrc = Files.readString(Path.of("scripts/BuildCleanTemplateDb.java"));
        assertFalse(buildCleanSrc.contains("\"job_feedback_log\""), "job_feedback_log 不得入模板库白名单");
        assertFalse(buildCleanSrc.contains("\"comm_reply_draft\""), "comm_reply_draft 不得入模板库白名单");
        assertFalse(buildCleanSrc.contains("\"wpin_data\""), "wpin_data 不得入模板库白名单");
        assertFalse(buildCleanSrc.contains("\"wpin_config\""), "wpin_config 不得入模板库白名单");

        CanonicalJob canonical = WpinPlatformJobAdapter.toCanonical(existing);
        assertEquals(ScoringModels.PLATFORM_WPIN, canonical.getPlatform());
        assertEquals("wpin:88412", canonical.getJobKey());
    }
    @Test
    void migratesExistingWpinRowsAndEnablesObservationActions(@TempDir Path tempDir) throws Exception {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + tempDir.resolve("wpin.db"));
        try (var connection = dataSource.getConnection(); var sql = connection.createStatement()) {
            sql.execute("""
                    CREATE TABLE wpin_data (
                        id INTEGER PRIMARY KEY, job_key TEXT, country_region TEXT, last_seen_at TEXT,
                        observation_status TEXT, user_ignored INTEGER, user_archived INTEGER, updated_at TEXT
                    )
                    """);
            sql.execute("""
                    INSERT INTO wpin_data (id, job_key, observation_status, user_ignored, user_archived, updated_at)
                    VALUES (1, 'wpin:1', 'ACTIVE', 0, 0, '2026-12-08T12:00:00')
                    """);
        }
        var initializer = new ScoringSchemaInitializer(dataSource);
        initializer.ensureSchema();
        initializer.ensureSchema();

        var adapter = new WpinPlatformJobAdapter(null, dataSource);
        assertTrue(adapter.updateObservationStatus(1L, "IGNORED"));
        assertTrue(adapter.updateObservationStatus(1L, "CLOSED_CONFIRMED"));
        assertTrue(adapter.updateObservationStatus(1L, "ACTIVE"));
        try (var connection = dataSource.getConnection(); var sql = connection.createStatement();
             var row = sql.executeQuery("SELECT recruitment_status, user_ignored, user_archived, updated_at FROM wpin_data WHERE id = 1")) {
            assertTrue(row.next());
            assertNull(row.getString("recruitment_status"));
            assertEquals(0, row.getInt("user_ignored"));
            assertEquals(0, row.getInt("user_archived"));
            assertEquals("2026-12-08T12:00:00", row.getString("updated_at"));
        }
    }

    @Test
    void sharedKeywordKeepsBothTracks() {
        JobTrackMapper tracks = mock(JobTrackMapper.class);
        JobTrackEntity first = new JobTrackEntity();
        first.setId(7L);
        first.setPlatformsJson("[\"wpin\"]");
        first.setSearchKeywordsJson("[\"项目经理\"]");
        JobTrackEntity second = new JobTrackEntity();
        second.setId(8L);
        second.setPlatformsJson("[\"wpin\"]");
        second.setSearchKeywordsJson("[\"项目经理\"]");
        when(tracks.selectList(any())).thenReturn(List.of(first, second));

        WpinService service = new WpinService(null, null, tracks);
        assertEquals(List.of(new WpinService.KeywordTask("项目经理", List.of(7L, 8L))),
                service.resolveKeywordTasks(null));
        assertEquals(List.of(new WpinService.KeywordTask("项目经理", List.of(8L))),
                service.resolveKeywordTasks(8L));
    }

    @Test
    void duplicateDetailsShareOneAttemptAndFailuresSpendBudget() {
        var browser = mock(PlaywrightManager.class);
        var service = mock(WpinService.class);
        Page page = mock(Page.class);
        when(browser.callWithUnauthenticatedPage(any())).thenAnswer(invocation -> {
            Function<Page, WpinCollector.CollectionResult> action = invocation.getArgument(0);
            return action.apply(page);
        });
        when(service.getConfig()).thenReturn(WpinConfigDto.builder().detailBudgetPerRun(2).build());
        when(service.remainingDailyDetailBudget()).thenReturn(2);
        when(service.resolveKeywordTasks(null)).thenReturn(List.of(
                new WpinService.KeywordTask("生产", List.of(7L)), new WpinService.KeywordTask("制造", List.of(8L))));
        when(service.upsertJob(any(), eq(false), anyList(), anyString()))
                .thenAnswer(invocation -> new WpinService.UpsertOutcome(invocation.getArgument(0), false));
        when(page.content()).thenReturn("""
                <div class="J_jobsList">
                  <a href="/jobs/jobs-show-42-.htm">海外生产经理</a>
                  <div class="td-j-w">20K</div>
                </div>
                """);
        when(page.navigate(contains("/jobs/jobs-show-42-"), any(Page.NavigateOptions.class)))
                .thenThrow(new PlaywrightException("fixture timed out"));
        WpinCollector collector = new WpinCollector();
        ReflectionTestUtils.setField(collector, "playwrightManager", browser);
        ReflectionTestUtils.setField(collector, "wpinService", service);

        var result = collector.executeCollection(null, () -> false, null);
        assertEquals(2, result.getScannedCount());
        assertEquals(0, result.getDetailFetchedCount());
        verify(page, times(1)).navigate(contains("/jobs/jobs-show-42-"), any(Page.NavigateOptions.class));
        verify(service).recordDetailAttempts(1);

        var detail = WpinCollector.parseDetailPageHtml("<p>带领3000人团队</p>", null);
        assertNull(detail.getSalary());
    }

    @Test
    void lightweightWpinStatusHydratesPersistedRiskCooldownOnceAfterRestart() {
        WpinService service = mock(WpinService.class);
        WpinCollector collector = mock(WpinCollector.class);
        PlatformRiskCooldown cooldown = mock(PlatformRiskCooldown.class);
        when(cooldown.isActive(eq(ScoringModels.PLATFORM_WPIN), any())).thenReturn(true);

        WpinMonitorScheduler scheduler = new WpinMonitorScheduler(service, collector);
        ReflectionTestUtils.setField(scheduler, "platformRiskCooldown", cooldown);

        assertEquals(Boolean.TRUE, scheduler.getStatusSnapshot(false).get("pausedByRisk"));
        assertEquals(Boolean.TRUE, scheduler.getStatusSnapshot(false).get("pausedByRisk"));
        verify(cooldown, times(1)).isActive(eq(ScoringModels.PLATFORM_WPIN), any());

        scheduler.resumeFromRisk();
        assertEquals(Boolean.FALSE, scheduler.getStatusSnapshot(false).get("pausedByRisk"));
        verify(cooldown).clear(ScoringModels.PLATFORM_WPIN);
    }

}
