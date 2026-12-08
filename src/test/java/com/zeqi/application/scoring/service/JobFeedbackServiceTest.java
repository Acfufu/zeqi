package com.zeqi.application.scoring.service;

import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.dto.ScoringModels.HardVetoRules;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.entity.JobFeedbackEntity;
import com.zeqi.application.scoring.mapper.JobFeedbackMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformJobAdapter;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class JobFeedbackServiceTest {

    @Test
    void recordFeedbackPopulatesJobMetadataAndDeduplicatesWithinTenMinutes() {
        List<JobFeedbackEntity> store = new ArrayList<>();
        AtomicLong seq = new AtomicLong(1);
        JobFeedbackMapper mapper = mock(JobFeedbackMapper.class);
        when(mapper.selectList(any())).thenAnswer(inv -> {
            com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<?> query = inv.getArgument(0);
            assertTrue(query.getSqlSegment().contains("track_id"));
            Long trackId = query.getParamNameValuePairs().values().stream()
                    .filter(Long.class::isInstance).map(Long.class::cast).findFirst().orElse(null);
            return store.stream().filter(row -> java.util.Objects.equals(trackId, row.getTrackId())).toList();
        });
        when(mapper.insert(any(JobFeedbackEntity.class))).thenAnswer(inv -> {
            JobFeedbackEntity e = inv.getArgument(0);
            e.setId(seq.getAndIncrement());
            store.add(e);
            return 1;
        });
        when(mapper.updateById(any(JobFeedbackEntity.class))).thenReturn(1);

        PlatformJobAdapter adapter = mock(PlatformJobAdapter.class);
        CanonicalJob job = CanonicalJob.builder()
                .platform(ScoringModels.PLATFORM_BOSS)
                .id(42L)
                .jobKey("boss:enc-42")
                .companyName("星海科技")
                .jobName("运营专员")
                .industry("互联网外包")
                .companyScale("100-499人")
                .salary("8-12K")
                .build();
        when(adapter.getJobById(42L)).thenReturn(job);

        PlatformJobAdapterRegistry registry = mock(PlatformJobAdapterRegistry.class);
        when(registry.find(ScoringModels.PLATFORM_BOSS)).thenReturn(Optional.of(adapter));

        JobFeedbackService service = new JobFeedbackService(mapper, registry, null, null);

        JobFeedbackEntity first = service.recordFeedback(JobFeedbackService.FeedbackRecordRequest.builder()
                .platform("boss")
                .jobId(42L)
                .actionType(JobFeedbackService.ACTION_IGNORE)
                .reasonCode(JobFeedbackService.REASON_OTHER)
                .build());

        assertNotNull(first);
        assertEquals("boss:enc-42", first.getJobKey());
        assertEquals("互联网外包", first.getIndustry());
        assertEquals("100-499人", first.getCompanyScale());
        assertEquals(10.0, first.getSalaryMedianK());
        assertEquals(1, store.size());

        // 用户在 10 分钟内点选了具体原因胶囊，应原地更新而非重复插入
        JobFeedbackEntity updated = service.recordFeedback(JobFeedbackService.FeedbackRecordRequest.builder()
                .platform("boss")
                .jobId(42L)
                .actionType(JobFeedbackService.ACTION_IGNORE)
                .reasonCode(JobFeedbackService.REASON_SALARY_LOW)
                .reasonNote("低于 13K 底线")
                .build());

        assertEquals(first.getId(), updated.getId());
        assertEquals(JobFeedbackService.REASON_SALARY_LOW, updated.getReasonCode());
        assertEquals("低于 13K 底线", updated.getReasonNote());
        assertEquals(1, store.size());
        verify(mapper, times(1)).updateById(any(JobFeedbackEntity.class));
        var otherTrack = service.recordFeedback(JobFeedbackService.FeedbackRecordRequest.builder()
                .platform("boss").jobId(42L).trackId(7L)
                .reasonCode(JobFeedbackService.REASON_LOCATION_BAD).build());
        assertNotEquals(first.getId(), otherTrack.getId());
        assertEquals(JobFeedbackService.REASON_SALARY_LOW, first.getReasonCode());
        assertNull(first.getTrackId());
        assertEquals(7L, otherTrack.getTrackId());
        // 严禁调用任何会修改岗位 updated_at 的写方法
        verify(adapter, never()).markDelivered(any());
        verify(adapter, never()).updateObservationStatus(any(), any());
    }

    @Test
    void insightsAggregatesReasonsAndGeneratesDeterministicSuggestions() {
        JobFeedbackMapper mapper = mock(JobFeedbackMapper.class);
        LocalDateTime now = LocalDateTime.now();
        List<JobFeedbackEntity> rows = List.of(
                row(1L, JobFeedbackService.ACTION_IGNORE, JobFeedbackService.REASON_SALARY_LOW, "软件服务", "100-499人", 10.0, now),
                row(2L, JobFeedbackService.ACTION_IGNORE, JobFeedbackService.REASON_SALARY_LOW, "软件服务", "100-499人", 11.0, now),
                row(3L, JobFeedbackService.ACTION_IGNORE, JobFeedbackService.REASON_SALARY_LOW, "电商", "20-99人", 12.0, now),
                row(4L, JobFeedbackService.ACTION_BLACKLIST_COMPANY, JobFeedbackService.REASON_COMPANY_RISK, "软件外包", "100-499人", 15.0, now),
                row(5L, JobFeedbackService.ACTION_BLACKLIST_COMPANY, JobFeedbackService.REASON_COMPANY_RISK, "软件外包", "100-499人", 16.0, now)
        );
        when(mapper.selectList(any())).thenReturn(rows);

        PreferenceProfileService profileService = mock(PreferenceProfileService.class);
        PreferenceProfileDto profile = PreferenceProfileDto.builder()
                .hardFloorSalaryK(9)
                .excludeKeywords(List.of("电销"))
                .hardVetoRules(HardVetoRules.builder().vetoOutsource(false).build())
                .build();
        when(profileService.getOrCreateActiveProfile()).thenReturn(profile);

        JobFeedbackService service = new JobFeedbackService(mapper, null, profileService, null);
        JobFeedbackService.FeedbackInsightsDto insights = service.getInsights(30, null);

        assertEquals(5, insights.getTotalCount());
        assertEquals(3, insights.getIgnoreCount());
        assertEquals(2, insights.getBlacklistCount());
        assertEquals(2, insights.getReasonDistribution().size());
        assertEquals(JobFeedbackService.REASON_SALARY_LOW, insights.getReasonDistribution().get(0).getCode());
        assertEquals(3, insights.getReasonDistribution().get(0).getCount());
        assertFalse(insights.getTopIndustries().isEmpty());
        assertFalse(insights.getTopScales().isEmpty());
        assertFalse(insights.getSalaryBands().isEmpty());

        // 应同时命中：提高硬底薪、开启外包红线、将「软件外包」加入排除关键词（最多 3 条）
        assertEquals(3, insights.getSuggestions().size());
        List<String> types = insights.getSuggestions().stream()
                .map(JobFeedbackService.TuningSuggestionDto::getActionType)
                .toList();
        assertTrue(types.contains(JobFeedbackService.SUGGEST_RAISE_HARD_FLOOR));
        assertTrue(types.contains(JobFeedbackService.SUGGEST_ENABLE_OUTSOURCE_VETO));
        assertTrue(types.contains(JobFeedbackService.SUGGEST_ADD_EXCLUDE_KEYWORD));

        var floorSug = insights.getSuggestions().stream()
                .filter(s -> JobFeedbackService.SUGGEST_RAISE_HARD_FLOOR.equals(s.getActionType()))
                .findFirst().orElseThrow();
        assertEquals("13", floorSug.getSuggestedValue());

        var kwSug = insights.getSuggestions().stream()
                .filter(s -> JobFeedbackService.SUGGEST_ADD_EXCLUDE_KEYWORD.equals(s.getActionType()))
                .findFirst().orElseThrow();
        assertEquals("软件外包", kwSug.getSuggestedValue());
    }

    private static JobFeedbackEntity row(
            Long id, String action, String reason, String industry, String scale, Double salaryK, LocalDateTime at
    ) {
        JobFeedbackEntity e = new JobFeedbackEntity();
        e.setId(id);
        e.setPlatform("boss");
        e.setJobKey("boss:k" + id);
        e.setActionType(action);
        e.setReasonCode(reason);
        e.setIndustry(industry);
        e.setCompanyScale(scale);
        e.setSalaryMedianK(salaryK);
        e.setCreatedAt(at);
        return e;
    }
}
