package com.zeqi.worker.job51;

import com.zeqi.worker.utils.PlatformWebReadUtils.CapturedJson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class Job51ResumeSelectionTest {
    private static final String URL = "https://we.51job.com/api/resume/detail";
    private static final String EVALUATION = "熟悉供应链流程，负责跨区域采购管理、交付协调和仓库流程优化。".repeat(3);

    @Test
    void defaultMarkerAndEnvelopeDefaultIdBeatLongerResume() {
        String preferred = resume("short", "\"isDefault\":true,", "默认简历");
        String longer = resume("long", "\"updateTime\":\"2026-11-30\",", "长篇简历".repeat(50));
        String body = "{\"status\":\"1\",\"resultbody\":{\"resumes\":[" + longer + "," + preferred + "]}}";
        assertEquals("short", Job51PlatformResumeProvider.parseResumeJsonSnapshot(body).resumeId());
        String byId = body.replace("\"isDefault\":true,", "").replace("\"resumes\":", "\"defaultResumeId\":\"short\",\"resumes\":");
        assertEquals("short", Job51PlatformResumeProvider.parseResumeJsonSnapshot(byId).resumeId());
        assertEquals("short", Job51PlatformResumeProvider.pickBestResume(List.of(capture(longer), capture(preferred))).resumeId());
    }

    @Test
    void stableIdentityAndRecencyBeatLengthWhenDefaultIsMissing() {
        String anonymous = "{\"baseInfo\":{\"degreeName\":\"本科\"},\"selfEvaluation\":\"" + EVALUATION.repeat(10) + "\"}";
        String recent = resume("recent", "\"updateTime\":\"2026-11-30 12:00:00\",", "近期");
        String old = resume("old", "\"updateTime\":\"2025-10-01\",", "旧版".repeat(50));
        assertEquals("recent", Job51PlatformResumeProvider.pickBestResume(
                List.of(capture(anonymous), capture(old), capture(recent))).resumeId());
    }

    private static String resume(String id, String metadata, String description) {
        return "{\"resumeId\":\"" + id + "\"," + metadata
                + "\"baseInfo\":{\"degreeName\":\"本科\"},\"selfEvaluation\":\"" + EVALUATION + description + "\"}";
    }

    private static CapturedJson capture(String resume) {
        return new CapturedJson(URL, "{\"status\":\"1\",\"resultbody\":" + resume + "}");
    }
}
