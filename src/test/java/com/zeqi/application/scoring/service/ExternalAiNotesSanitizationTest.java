package com.zeqi.application.scoring.service;

import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.scoring.dto.M3DecisionModels;
import com.zeqi.application.scoring.dto.Phase3Models;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobApplicationTrackerEntity;
import com.zeqi.application.scoring.entity.JobEvaluationEntity;
import com.zeqi.application.scoring.mapper.JobApplicationTrackerMapper;
import com.zeqi.application.scoring.mapper.JobEvaluationMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.scoring.platform.PlatformJobAdapter;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.service.AiService;
import com.zeqi.application.service.BossService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ExternalAiNotesSanitizationTest {

    private static final String RAW_SENSITIVE_NOTES =
            "姓名：王小明，内推电话 13812345678，微信：wx_wangxiaoming，邮箱 wangxm@example.com，确认双休且年终 2 个月。";

    @Test
    void aiDeepAnalysisSanitizesCompanyUserNotesInStage1AndStage2Prompts() {
        BossJobDataEntity job = new BossJobDataEntity();
        job.setId(1L);
        job.setEncryptId("enc_1");
        job.setCompanyName("云溪科技");
        job.setJobName("高级产品经理");
        job.setSalary("25-35K");
        job.setLocation("上海");
        job.setJobDescription("负责 B 端产品规划与交付。");

        ScoringModels.PreferenceProfileDto profile = ScoringModels.PreferenceProfileDto.builder()
                .targetRoles(List.of("产品经理"))
                .coreSkills(List.of("SQL", "Axure"))
                .build();

        var snapshot = Phase3Models.CompanySnapshotDto.builder()
                .companyName("云溪科技")
                .userNotes(RAW_SENSITIVE_NOTES)
                .build();

        var research = new CompanyResearchService.CompanyResearchContext(
                "云溪科技", false, "none", false, 1,
                LocalDateTime.now(), LocalDateTime.now().plusDays(7),
                snapshot, List.of(), List.of(), List.of(), 0,
                RAW_SENSITIVE_NOTES, "company:云溪科技", "company:云溪科技"
        );

        JobEvaluationEntity eval = new JobEvaluationEntity();
        eval.setTotalScore(82.0);
        eval.setGrade("A");

        AiDeepAnalysisService svc = new AiDeepAnalysisService(null, null, null, null, null, null, null);
        Object localCtx = ReflectionTestUtils.invokeMethod(
                svc, "buildLocalContext", "boss", job, "boss:enc_1", profile, 1L, "具备 5 年产品规划经验");

        String stage1Prompt = ReflectionTestUtils.invokeMethod(
                AiDeepAnalysisService.class,
                "buildUserPrompt",
                job, profile, localCtx, research, JobIntelService.SanitizedIntelContext.empty()
        );
        assertNotNull(stage1Prompt);
        assertSanitized(stage1Prompt, "Stage 1 深度研判 Prompt");
        assertTrue(stage1Prompt.contains("确认双休且年终 2 个月"));

        String stage2Prompt = ReflectionTestUtils.invokeMethod(
                AiDeepAnalysisService.class,
                "buildInterviewPrepUserPrompt",
                job, profile, localCtx, eval, null, snapshot, List.of(), List.of(), RAW_SENSITIVE_NOTES
        );
        assertNotNull(stage2Prompt);
        assertSanitized(stage2Prompt, "Stage 2 面试攻略 Prompt");
        assertTrue(stage2Prompt.contains("确认双休且年终 2 个月"));
    }

    @Test
    void offerDecisionSanitizesTrackerUserNotesInNegotiationAndComparePrompts() {
        BossService bossService = mock(BossService.class);
        JobApplicationTrackerMapper trackerMapper = mock(JobApplicationTrackerMapper.class);
        JobEvaluationMapper evalMapper = mock(JobEvaluationMapper.class);

        BossJobDataEntity job = new BossJobDataEntity();
        job.setId(42L);
        job.setEncryptId("enc_42");
        job.setCompanyName("星河智算");
        job.setJobName("增长产品经理");
        job.setSalary("22-32K");
        job.setLocation("杭州");

        PlatformJobAdapter adapter = mock(PlatformJobAdapter.class);
        when(adapter.platform()).thenReturn(ScoringModels.PLATFORM_BOSS);
        when(adapter.getJobById(42L)).thenReturn(CanonicalJob.fromBossEntity(job));
        when(adapter.listAllJobs()).thenReturn(List.of(CanonicalJob.fromBossEntity(job)));

        JobApplicationTrackerEntity tracker = new JobApplicationTrackerEntity();
        tracker.setId(7L);
        tracker.setPlatform("boss");
        tracker.setJobKey(BossService.buildBossJobKey(job));
        tracker.setStage("OFFER");
        tracker.setSalaryNotes("HR 电话 13987654321，报价 28K*14");
        tracker.setUserNotes(RAW_SENSITIVE_NOTES);
        tracker.setUpdatedAt(LocalDateTime.now());
        when(trackerMapper.selectOne(any())).thenReturn(tracker);

        PlatformJobAdapterRegistry registry = new PlatformJobAdapterRegistry(List.of(adapter));
        OfferDecisionService service = new OfferDecisionService(null, trackerMapper, evalMapper, bossService);
        ReflectionTestUtils.setField(service, "adapterRegistry", registry);

        AtomicReference<String> negotiationPrompt = new AtomicReference<>();
        service.setLlmCallerForTesting((sys, usr, expectJson, timeout) -> {
            negotiationPrompt.set(usr);
            return new AiService.AiChatResult(
                    "{\"suggestedQuoteRange\":\"28-30K\",\"bottomLine\":\"26K\",\"alternativeTerms\":[],\"riskChecklist\":[],\"scriptSummary\":\"感谢认可\"}",
                    "test-model", "stop", 10, 10, 20, 100L
            );
        });

        var advice = service.generateAiNegotiationAdvice("boss", 42L, null);
        assertNotNull(advice);
        assertNotNull(negotiationPrompt.get());
        assertSanitized(negotiationPrompt.get(), "Offer 谈薪 Prompt");
        assertFalse(negotiationPrompt.get().contains("13987654321"), "薪资备注中的手机号必须脱敏");
        assertTrue(negotiationPrompt.get().contains("确认双休且年终 2 个月"));

        AtomicReference<String> comparePrompt = new AtomicReference<>();
        service.setLlmCallerForTesting((sys, usr, expectJson, timeout) -> {
            comparePrompt.set(usr);
            return new AiService.AiChatResult("### 1. 结论\n稳妥选择", "test-model", "stop", 10, 10, 20, 100L);
        });

        M3DecisionModels.OfferCompareRequest req = new M3DecisionModels.OfferCompareRequest();
        req.setUseAi(true);
        M3DecisionModels.OfferJobRef ref = new M3DecisionModels.OfferJobRef();
        ref.setPlatform("boss");
        ref.setJobId(42L);
        req.setItems(List.of(ref));

        var compare = service.compareOffers(req);
        assertNotNull(compare);
        assertNotNull(comparePrompt.get());
        assertSanitized(comparePrompt.get(), "多 Offer 对比 Prompt");
        assertTrue(comparePrompt.get().contains("确认双休且年终 2 个月"));
    }

    private static void assertSanitized(String prompt, String label) {
        assertFalse(prompt.contains("王小明"), label + " 不得泄露姓名");
        assertFalse(prompt.contains("13812345678"), label + " 不得泄露手机号");
        assertFalse(prompt.contains("wx_wangxiaoming"), label + " 不得泄露微信号");
        assertFalse(prompt.contains("wangxm@example.com"), label + " 不得泄露邮箱");
    }
}
