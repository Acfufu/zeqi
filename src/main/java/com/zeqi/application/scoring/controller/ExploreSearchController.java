package com.zeqi.application.scoring.controller;

import com.zeqi.application.scoring.dto.ExploreSearchModels.*;
import com.zeqi.application.scoring.service.ExploreAiAdvisorService;
import com.zeqi.application.scoring.service.ExploreSearchService;
import com.zeqi.application.scoring.service.StarredJobService;
import com.zeqi.application.util.UserFriendlyErrorTranslator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T-44 / T-46 / T-47：探索寻岗、全站跨平台星标关注与 AI 方向/岗位透视统一接口。
 */
@Slf4j
@RestController
@RequestMapping("/api/scoring")
@RequiredArgsConstructor
public class ExploreSearchController {

    private final ExploreSearchService exploreSearchService;
    private final StarredJobService starredJobService;
    private final ExploreAiAdvisorService exploreAiAdvisorService;

    // ==================== T-44：探索寻岗与最近 10 条历史 ====================

    @GetMapping("/explore/platforms")
    public ResponseEntity<Map<String, Object>> listExplorePlatforms() {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("success", true);
        resp.put("platforms", exploreSearchService.listPlatformReadiness());
        resp.put("aiConfigured", exploreAiAdvisorService.isAiConfigured());
        resp.put("starredCount", starredJobService.countStarredJobs());
        return ResponseEntity.ok(resp);
    }

    @PostMapping("/explore/search")
    public ResponseEntity<Map<String, Object>> search(@RequestBody TargetedSearchRequest req) {
        try {
            TargetedSearchResponse result = exploreSearchService.search(req);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("result", result);
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("探索寻岗执行失败", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", UserFriendlyErrorTranslator.translate(e, "探索寻岗执行失败")
            ));
        }
    }

    @GetMapping("/explore/history")
    public ResponseEntity<Map<String, Object>> listHistory() {
        return ResponseEntity.ok(Map.of(
                "success", true,
                "history", exploreSearchService.listHistory()
        ));
    }

    @DeleteMapping("/explore/history/{id}")
    public ResponseEntity<Map<String, Object>> deleteHistory(@PathVariable Long id) {
        boolean ok = exploreSearchService.deleteHistory(id);
        return ResponseEntity.ok(Map.of(
                "success", ok,
                "history", exploreSearchService.listHistory()
        ));
    }

    @DeleteMapping("/explore/history")
    public ResponseEntity<Map<String, Object>> clearHistory() {
        exploreSearchService.clearHistory();
        return ResponseEntity.ok(Map.of(
                "success", true,
                "history", List.of()
        ));
    }

    @PostMapping("/explore/sample-fetch-jd")
    public ResponseEntity<Map<String, Object>> fetchSampleJds(@RequestBody SampleJdFetchRequest req) {
        try {
            SampleJdFetchResponse result = exploreSearchService.fetchSampleJds(req);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("result", result);
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("抽样补拉岗位 JD 失败", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", UserFriendlyErrorTranslator.translate(e, "抽样补拉岗位 JD 失败")
            ));
        }
    }

    // ==================== T-46：全站 6 平台星标关注与闭环收录 ====================

    @GetMapping("/stars")
    public ResponseEntity<Map<String, Object>> listStarredJobs(
            @RequestParam(value = "platform", required = false) String platform,
            @RequestParam(value = "trackId", required = false) Long trackId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "sortBy", required = false, defaultValue = "latest") String sortBy
    ) {
        List<StarredJobItemDto> items = starredJobService.listStarredJobs(platform, trackId, keyword, sortBy);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("success", true);
        resp.put("items", items);
        resp.put("total", items.size());
        return ResponseEntity.ok(resp);
    }

    @PostMapping("/stars/toggle")
    public ResponseEntity<Map<String, Object>> toggleStar(@RequestBody ToggleStarRequest req) {
        try {
            StarredJobItemDto item = starredJobService.toggleLocalJobStar(req);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("starred", req != null && req.isStarred());
            resp.put("item", item);
            resp.put("starredCount", starredJobService.countStarredJobs());
            resp.put("message", req != null && req.isStarred() ? "已加入「我关注的岗位」" : "已取消关注");
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("切换星标关注失败", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", UserFriendlyErrorTranslator.translate(e, "更新星标状态失败")
            ));
        }
    }

    @PostMapping("/stars/ingest")
    public ResponseEntity<Map<String, Object>> ingestAndStar(@RequestBody IngestAndStarRequest req) {
        try {
            StarredJobService.IngestResult result = starredJobService.ingestCandidate(req);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("platform", result.platform());
            resp.put("jobKey", result.jobKey());
            resp.put("sourceRowId", result.sourceRowId());
            resp.put("insertedNew", result.insertedNew());
            resp.put("starred", result.starred());
            resp.put("starItem", result.starItem());
            resp.put("recommendation", result.recommendation());
            resp.put("starredCount", starredJobService.countStarredJobs());
            resp.put("message", result.starred()
                    ? (result.insertedNew() ? "已收录到平台库并加入「我关注的岗位」" : "已关联本机已有岗位并加入「我关注的岗位」")
                    : "已收录到本机平台库，可直接拉取完整 JD 与研判");
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("收录寻岗候选岗位失败", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", UserFriendlyErrorTranslator.translate(e, "收录岗位失败")
            ));
        }
    }

    @PutMapping("/stars/note")
    public ResponseEntity<Map<String, Object>> updateStarNote(@RequestBody Map<String, String> body) {
        try {
            String platform = body.get("platform");
            String jobKey = body.get("jobKey");
            String note = body.get("note");
            StarredJobItemDto updated = starredJobService.updateNote(platform, jobKey, note);
            return ResponseEntity.ok(Map.of("success", true, "item", updated));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    // ==================== T-47：AI 方向探索与岗位全景透视 ====================

    @PostMapping("/explore/ai/directions")
    public ResponseEntity<Map<String, Object>> exploreDirections(@RequestBody DirectionExploreRequest req) {
        try {
            DirectionExploreResponse result = exploreAiAdvisorService.exploreDirections(req);
            return ResponseEntity.ok(Map.of("success", true, "result", result));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("AI 方向探索失败", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", UserFriendlyErrorTranslator.translate(e, "AI 方向探索失败")
            ));
        }
    }

    @PostMapping("/explore/ai/insight")
    public ResponseEntity<Map<String, Object>> analyzeSearchResults(@RequestBody ExploreAiInsightRequest req) {
        try {
            ExploreAiInsightResponse result = exploreAiAdvisorService.analyzeSearchResults(req);
            return ResponseEntity.ok(Map.of("success", true, "result", result));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("AI 岗位全景分析失败", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", UserFriendlyErrorTranslator.translate(e, "AI 岗位全景分析失败")
            ));
        }
    }
}
