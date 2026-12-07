package com.zeqi.application.scoring.service;

import com.zeqi.application.entity.BossJobDataEntity;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

class SoeQualificationFilterTest {
    @Test
    void professionFilterIgnoresDutiesAndRespectsUnrestrictedMajors() {
        var job = new BossJobDataEntity();
        job.setJobName("设备采购专员");
        job.setJobDescription("负责计算机设备采购");
        job.setMajorRequirements("仅限会计学");
        assertFalse(BossRecommendationService.matchesSoeFilters(job, null, null, "计算机", false, LocalDateTime.now()));
        assertTrue(BossRecommendationService.matchesSoeFilters(job, null, null, "会计学", false, LocalDateTime.now()));
        job.setMajorRequirements("专业不限");
        assertTrue(BossRecommendationService.matchesSoeFilters(job, null, null, "计算机", false, LocalDateTime.now()));
    }

    @Test
    void specificEducationAlternativesAndExplicitNoRequirementAreRespected() {
        var job = new BossJobDataEntity();
        job.setJobName("博士后管理专员");
        job.setDegree("学历不限");
        assertEquals("学历不限", PreScreenScoringService.effectiveJobDegree(job));
        assertEquals(0, PreScreenScoringService.compareJobDegreeToUserDegree("本科或硕士", "本科"));
        assertEquals(1, PreScreenScoringService.compareJobDegreeToUserDegree("硕士研究生及以上学历", "本科"));
    }
}
