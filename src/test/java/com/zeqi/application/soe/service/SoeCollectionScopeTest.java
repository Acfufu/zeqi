package com.zeqi.application.soe.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.notification.dto.NotificationModels;
import com.zeqi.application.notification.service.NotificationDispatchService;
import com.zeqi.application.notification.service.NotificationRhythmService;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobEvaluationEntity;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.mapper.JobEvaluationMapper;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.soe.collector.SoeCollector;
import com.zeqi.application.soe.collector.SoeCollector.CollectedSoeItem;
import com.zeqi.application.soe.dto.SoeModels.SourceItemView;
import com.zeqi.application.soe.entity.SoeJobEntity;
import com.zeqi.application.soe.mapper.SoeJobMapper;
import com.zeqi.worker.dto.JobProgressMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SoeCollectionScopeTest {
    @Test
    void collectionAndDirectoryUseTheSameActiveBindingsAndSingleTrackRejectsUnrelatedJobs() throws Exception {
        var trackService = mock(JobTrackService.class);
        var south = track(2L, "[\"soe\"]", "会计");
        var north = track(3L, "[\"boss\"]", "开发");
        when(trackService.listTrackEntities()).thenReturn(List.of(south, north));
        when(trackService.getProfileForTrack(2L)).thenReturn(profile("南宁"));

        var config = mock(SoeService.class);
        when(config.getConfig()).thenReturn(SoeService.defaultConfigDto());
        var catalog = mock(SoeSourceCatalogService.class);
        var mapper = mock(SoeJobMapper.class);
        var collector = mock(SoeCollector.class);
        var source = SourceItemView.builder().id("test").name("示例").engine("test").build();
        when(catalog.listRunnableEnabledSources(List.of("南宁"))).thenReturn(List.of(source));
        when(collector.supports("test")).thenReturn(true);
        when(collector.collect(eq(source), any(), eq(List.of("南宁")), eq(List.of("会计")), any()))
                .thenReturn(List.of(item("south", "南宁", "会计"), item("north", "北京", "开发")));

        var collection = new SoeCollectionService(config, catalog, mapper, new SoeTrackMatcher(), List.of(collector));
        ReflectionTestUtils.setField(collection, "jobTrackService", trackService);
        var directory = new SoeSourceCatalogService(null, null);
        ReflectionTestUtils.setField(directory, "jobTrackService", trackService);
        assertEquals(List.of("南宁"), directory.resolveEffectiveTargetCities());
        assertThrows(IllegalArgumentException.class, () -> collection.executeRun(null, 3L, () -> false, null));
        collection.executeRun(null, 2L, () -> false, null);
        var persisted = ArgumentCaptor.forClass(SoeJobEntity.class);
        verify(mapper).insert(persisted.capture());
        assertEquals("south", persisted.getValue().getJobKey());
        assertEquals("[2]", persisted.getValue().getTrackIdsJson());
    }

    @Test
    void importsUseDefaultInheritedDirections() {
        var tracks = mock(JobTrackService.class);
        when(tracks.listTrackEntities()).thenReturn(List.of(track(7L, "[\"boss\"]", "会计")));
        when(tracks.isSoeUsingDefaultInheritedTracks()).thenReturn(true);
        when(tracks.getProfileForTrack(7L)).thenReturn(profile("南宁"));
        var mapper = mock(SoeJobMapper.class);
        var collection = new SoeCollectionService(null, null, mapper, new SoeTrackMatcher(), List.of());
        ReflectionTestUtils.setField(collection, "jobTrackService", tracks);
        collection.importJobs(List.of(item("imported", "南宁", "会计")));
        var persisted = ArgumentCaptor.forClass(SoeJobEntity.class);
        verify(mapper).insert(persisted.capture());
        assertEquals("[7]", persisted.getValue().getTrackIdsJson());
    }

    @Test
    void localHousekeepingRunsWithoutSourcesAndLastSourceCanStop() throws Exception {
        var config = mock(SoeService.class);
        when(config.getConfig()).thenReturn(SoeService.defaultConfigDto());
        when(config.expireOverdueJobs(any())).thenReturn(2);
        var catalog = mock(SoeSourceCatalogService.class);
        var collector = mock(SoeCollector.class);
        var collection = new SoeCollectionService(config, catalog, null, new SoeTrackMatcher(), List.of(collector));
        assertEquals(2, collection.executeRun(null, null, () -> false, null).getExpiredCount());

        var source = SourceItemView.builder().id("test").name("示例").engine("test").build();
        when(catalog.listRunnableEnabledSources(List.of())).thenReturn(List.of(source));
        when(collector.supports("test")).thenReturn(true);
        var stop = new AtomicBoolean();
        when(collector.collect(any(), any(), anyList(), anyList(), any())).thenAnswer(inv -> {
            stop.set(true);
            return List.of();
        });
        List<JobProgressMessage> progress = new ArrayList<>();
        assertTrue(collection.executeRun(null, null, stop::get, progress::add).isStoppedEarly());
        assertEquals("STOPPED", progress.getLast().getType());
    }

    @Test
    void schedulerReleasesRunFlagAfterConfigurationReadFailure() {
        var config = mock(SoeService.class);
        when(config.getConfig()).thenThrow(new IllegalStateException("temporary failure"));
        var collection = mock(SoeCollectionService.class);
        when(collection.executeRun(isNull(), isNull(), any(), any()))
                .thenReturn(SoeCollectionService.RunResult.builder().summaryMessage("完成").build());
        var scheduler = new SoeMonitorScheduler(config, null, collection);
        assertTrue(scheduler.runNowAsync(null, null, "MANUAL"));
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            while (scheduler.isRunning()) Thread.sleep(10);
        });
        assertTrue(scheduler.runNowAsync(null, null, "MANUAL"));
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            while (scheduler.isRunning()) Thread.sleep(10);
        });
    }

    @Test
    void deadlineReminderHonorsCurrentVetoAndMarksOnlyTheEightDisplayedJobs() {
        var mapper = mock(SoeJobMapper.class);
        var evaluations = mock(JobEvaluationMapper.class);
        var notifications = mock(NotificationRhythmService.class);
        var collection = new SoeCollectionService(null, null, mapper, new SoeTrackMatcher(), List.of());
        ReflectionTestUtils.setField(collection, "jobEvaluationMapper", evaluations);
        ReflectionTestUtils.setField(collection, "notificationRhythmService", notifications);
        LocalDateTime deadline = LocalDateTime.now().plusHours(1);
        List<SoeJobEntity> jobs = IntStream.range(0, 10).mapToObj(i -> {
            var job = new SoeJobEntity();
            job.setId((long) i + 1);
            job.setJobKey("job:" + i);
            job.setDeadlineAt(deadline.plusMinutes(i));
            return job;
        }).toList();
        when(mapper.selectList(any())).thenAnswer(inv -> {
            var query = (QueryWrapper<?>) inv.getArgument(0);
            assertTrue(query.getSqlSegment().replace(" ", "").contains("ORDERBYdeadline_atASC,idASC"));
            return jobs;
        });
        when(evaluations.selectList(any())).thenAnswer(inv -> {
            var query = (QueryWrapper<?>) inv.getArgument(0);
            query.getSqlSegment();
            if (query.getParamNameValuePairs().containsValue("job:0")) {
                return List.of(grade(ScoringModels.STAGE_PRE_SCREEN, "D", 1), grade(ScoringModels.STAGE_AI_DEEP, "A", 0));
            }
            return List.of(grade(ScoringModels.STAGE_PRE_SCREEN, "A", 0));
        });
        when(notifications.dispatchSoeDeadlineReminder(anyList(), anyInt(), any())).thenAnswer(inv -> {
            List<BossJobDataEntity> included = inv.getArgument(0);
            assertEquals(List.of(2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L), included.stream().map(BossJobDataEntity::getId).toList());
            return NotificationModels.DispatchSummary.builder().sentChannels(1).build();
        });
        assertEquals(8, collection.checkAndDispatchDeadlineReminders(SoeService.defaultConfigDto()));
        verify(mapper, times(8)).update(isNull(), argThat(wrapper ->
                ((UpdateWrapper<?>) wrapper).getSqlSet().startsWith("deadline_notified_at=")));
    }

    @Test
    void deadlineMessageUsesNeutralStealthCopy() {
        var dispatch = mock(NotificationDispatchService.class);
        var rhythm = new NotificationRhythmService(dispatch, null, null, null, null);
        when(dispatch.getPolicy()).thenReturn(NotificationModels.NotificationPolicyDto.builder().enabled(true).build());
        when(dispatch.hasEnabledChannelForScope(anyString())).thenReturn(true);
        var job = new BossJobDataEntity();
        job.setJobName("示例报名岗");
        rhythm.dispatchSoeDeadlineReminder(List.of(job), 3, LocalDateTime.of(2026, 12, 7, 12, 0));
        var message = ArgumentCaptor.forClass(NotificationModels.NotificationMessage.class);
        verify(dispatch).dispatch(message.capture());
        assertTrue(message.getValue().getTitle().contains("网申"));
        assertFalse(message.getValue().getStealthTitle().contains("央国企"));
        assertFalse(message.getValue().getStealthPlainText().contains("网申"));
    }

    private static JobEvaluationEntity grade(String stage, String grade, int veto) {
        var result = new JobEvaluationEntity();
        result.setTrackId(1L);
        result.setEvalStage(stage);
        result.setGrade(grade);
        result.setVetoTriggered(veto);
        return result;
    }

    private static ScoringModels.PreferenceProfileDto profile(String city) {
        return ScoringModels.PreferenceProfileDto.builder().homeCity(city).build();
    }

    private static JobTrackEntity track(long id, String platforms, String keyword) {
        var track = new JobTrackEntity();
        track.setId(id);
        track.setName(keyword);
        track.setEnabled(1);
        track.setPlatformsJson(platforms);
        track.setSearchKeywordsJson(SoeService.toJson(List.of(keyword)));
        return track;
    }

    private static CollectedSoeItem item(String key, String city, String job) {
        return CollectedSoeItem.builder().jobKey(key).location(city).jobName(job).build();
    }
}
