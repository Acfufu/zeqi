package com.zeqi.application.scoring;

import com.zeqi.application.scoring.dto.ScoringModels.EvaluationSummaryDto;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.dto.ScoringModels.RecommendationItemDto;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.scoring.platform.WpinPlatformJobAdapter;
import com.zeqi.application.scoring.service.OptionalPlatformVisibilityService;
import com.zeqi.application.scoring.service.OverviewService;
import com.zeqi.application.wpin.entity.WpinJobEntity;
import com.zeqi.application.wpin.mapper.WpinJobMapper;
import com.zeqi.application.wpin.service.WpinService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OverviewServiceTest {

    @Test
    void selectPriorityJobsPrioritizesActiveHighGradeAndExcludesClosedIgnored() {
        RecommendationItemDto closedHigh = RecommendationItemDto.builder()
                .id(1L).jobName("已关闭S岗").platformClosed(true).hrActiveStatus("刚刚活跃").hrStatusObservedAt(java.time.LocalDateTime.now())
                .preScreen(EvaluationSummaryDto.builder().grade("S").totalScore(95.0).build())
                .build();
        RecommendationItemDto coldHigh = RecommendationItemDto.builder()
                .id(2L).jobName("冷HR高分S岗").hrActiveStatus("半年前活跃").hrStatusObservedAt(java.time.LocalDateTime.now())
                .preScreen(EvaluationSummaryDto.builder().grade("S").totalScore(92.0).build())
                .build();
        RecommendationItemDto hotA = RecommendationItemDto.builder()
                .id(3L).jobName("活跃HR优质A岗").hrActiveStatus("刚刚活跃").hrStatusObservedAt(java.time.LocalDateTime.now())
                .preScreen(EvaluationSummaryDto.builder().grade("A").totalScore(84.0).build())
                .build();
        RecommendationItemDto hotS = RecommendationItemDto.builder()
                .id(4L).jobName("活跃HR顶级S岗").hrActiveStatus("今日活跃").hrStatusObservedAt(java.time.LocalDateTime.now())
                .preScreen(EvaluationSummaryDto.builder().grade("S").totalScore(89.5).build())
                .build();
        RecommendationItemDto hotB = RecommendationItemDto.builder()
                .id(5L).jobName("活跃HR普通B岗").hrActiveStatus("刚刚活跃").hrStatusObservedAt(java.time.LocalDateTime.now())
                .preScreen(EvaluationSummaryDto.builder().grade("B").totalScore(76.0).build())
                .build();
        RecommendationItemDto ignoredS = RecommendationItemDto.builder()
                .id(6L).jobName("已忽略S岗").userIgnored(true).hrActiveStatus("刚刚活跃").hrStatusObservedAt(java.time.LocalDateTime.now())
                .preScreen(EvaluationSummaryDto.builder().grade("S").totalScore(91.0).build())
                .build();

        List<RecommendationItemDto> top = OverviewService.selectPriorityJobs(
                List.of(closedHigh, coldHigh, hotA, hotS, hotB, ignoredS), 6
        );

        assertEquals(4, top.size());
        assertEquals(4L, top.get(0).getId());
        assertEquals(3L, top.get(1).getId());
        assertEquals(2L, top.get(2).getId());
        assertEquals(5L, top.get(3).getId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void getHomeOverviewReturnsAllFourPlatformsAndHandlesNullDependencies() {
        OverviewService svc = new OverviewService(null, null, null, null, null, null, null);
        Map<String, Object> summary = svc.getHomeOverview();
        assertEquals(Boolean.TRUE, summary.get("success"));
        assertNotNull(summary.get("alerts"));
        assertNotNull(summary.get("funnelKpi"));
        assertNotNull(summary.get("marketPulse"));
        assertTrue(((List<?>) summary.get("priorityItems")).isEmpty());
        assertTrue(((List<?>) summary.get("recentRuns")).isEmpty());

        List<Map<String, Object>> platforms = (List<Map<String, Object>>) summary.get("platforms");
        assertEquals(6, platforms.size());
        assertEquals("boss", platforms.get(0).get("code"));
        assertEquals(Boolean.TRUE, platforms.get(0).get("scoringEnabled"));
        assertEquals("liepin", platforms.get(1).get("code"));
        assertEquals("51job", platforms.get(2).get("code"));
        assertEquals("zhilian", platforms.get(3).get("code"));
        assertEquals("soe", platforms.get(4).get("code"));
        assertEquals(Boolean.FALSE, platforms.get(4).get("requiresLogin"));
        assertEquals("wpin", platforms.get(5).get("code"));
        assertEquals(Boolean.TRUE, platforms.get(5).get("requiresLogin"));
    }

    @Test
    void hiddenWpinJobsCountForColdStartWithoutAddingHiddenPlatformCards() {
        var service = overviewWithWpin();
        var visibility = new OptionalPlatformVisibilityService(null, null);
        visibility.setHiddenPlatforms(List.of("wpin"));
        ReflectionTestUtils.setField(service, "optionalPlatformVisibilityService", visibility);

        for (Map<String, Object> summary : List.of(service.getHomeOverview(), service.getHomeOverview(42L))) {
            Map<?, ?> kpi = (Map<?, ?>) summary.get("funnelKpi");
            assertEquals(0, kpi.get("activeTotalCount"));
            assertEquals(1, kpi.get("globalActiveTotalCount"));
            assertEquals(5, ((List<?>) summary.get("platforms")).size());
        }
    }

    @Test
    void wpinDeliveriesAddToDailyTotalWithoutAddingQuota() {
        var service = overviewWithWpin();
        var wpin = mock(WpinService.class);
        when(wpin.countTodayDeliveredJobs()).thenReturn(2L);
        ReflectionTestUtils.setField(service, "wpinService", wpin);

        Map<?, ?> kpi = (Map<?, ?>) service.getHomeOverview().get("funnelKpi");
        assertEquals(2, kpi.get("todayDeliveredCount"));
        assertEquals(30, kpi.get("dailyGreetLimit"));
    }

    private static OverviewService overviewWithWpin() {
        var wpinMapper = mock(WpinJobMapper.class);
        var job = new WpinJobEntity();
        job.setId(1L);
        job.setJobKey("wpin:100");
        job.setJobName("运维工程师");
        job.setExternalJobId("100");
        var closed = new WpinJobEntity();
        closed.setId(2L);
        closed.setJobKey("wpin:101");
        closed.setExternalJobId("101");
        closed.setRecruitmentStatus("停止招聘");
        when(wpinMapper.selectList(null)).thenReturn(List.of(job, closed));
        var registry = new PlatformJobAdapterRegistry(List.of(new WpinPlatformJobAdapter(wpinMapper, null)));
        var service = new OverviewService(null, null, null, null, null, null, null);
        service.setMultiPlatformDependenciesForTesting(registry, null, null, null, null, null, null);
        return service;
    }

    @Test
    void profileConfiguredCheckWorksAsExpected() {
        PreferenceProfileDto empty = new PreferenceProfileDto();
        assertFalse(OverviewService.isProfileConfigured(empty));

        PreferenceProfileDto withCity = new PreferenceProfileDto();
        withCity.setHomeCity("南宁");
        assertTrue(OverviewService.isProfileConfigured(withCity));
    }
}
