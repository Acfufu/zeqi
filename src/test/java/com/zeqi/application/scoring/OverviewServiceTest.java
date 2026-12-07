package com.zeqi.application.scoring;

import com.zeqi.application.scoring.dto.ScoringModels.EvaluationSummaryDto;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.dto.ScoringModels.RecommendationItemDto;
import com.zeqi.application.scoring.service.OverviewService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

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
        assertEquals(5, platforms.size());
        assertEquals("boss", platforms.get(0).get("code"));
        assertEquals(Boolean.TRUE, platforms.get(0).get("scoringEnabled"));
        assertEquals("liepin", platforms.get(1).get("code"));
        assertEquals("51job", platforms.get(2).get("code"));
        assertEquals("zhilian", platforms.get(3).get("code"));
        assertEquals("soe", platforms.get(4).get("code"));
        assertEquals(Boolean.FALSE, platforms.get(4).get("requiresLogin"));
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
