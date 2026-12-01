package com.zeqi.application.scoring.controller;

import com.zeqi.application.scoring.dto.M3DecisionModels.*;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.ApplicationTrackerService;
import com.zeqi.application.scoring.service.JobAnalysisQueueService;
import com.zeqi.application.scoring.service.JobIntelService;
import com.zeqi.application.scoring.service.OfferDecisionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M3（T-10 / T-11）：一手情报回填增量重评、谈薪议价参考卡与「面试与 Offer」决策工作台 REST API。
 */
@Slf4j
@RestController
@RequestMapping("/api/scoring")
@RequiredArgsConstructor
public class OfferIntelController {

    private final JobIntelService jobIntelService;
    private final OfferDecisionService offerDecisionService;
    private final JobAnalysisQueueService analysisQueueService;
    private final ApplicationTrackerService applicationTrackerService;

    // ==================== T-10：一手情报与增量重评 ====================

    @GetMapping("/{platform}/jobs/{id}/intel")
    public ResponseEntity<Map<String, Object>> getJobIntelBundle(
            @PathVariable String platform,
            @PathVariable Long id,
            @RequestParam(required = false) Long trackId
    ) {
        try {
            JobIntelBundleDto bundle = jobIntelService.buildIntelBundle(platform, id, trackId);
            return ResponseEntity.ok(Map.of("success", true, "bundle", bundle));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("加载岗位一手情报失败: platform={}, id={}", platform, id, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "加载一手情报失败"));
        }
    }

    @PostMapping("/{platform}/jobs/{id}/intel")
    public ResponseEntity<Map<String, Object>> addJobIntel(
            @PathVariable String platform,
            @PathVariable Long id,
            @RequestBody IntelUpsertRequest req
    ) {
        String normPlatform = ScoringModels.normalizePlatform(platform);
        JobIntelLogDto created;
        try {
            created = jobIntelService.addIntelLog(normPlatform, id, req);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("保存一手情报失败: platform={}, id={}", platform, id, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "保存一手情报失败"));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("log", created);
        body.put("message", "已记录一手情报");
        try {
            body.put("bundle", jobIntelService.buildIntelBundle(normPlatform, id, req.getTrackId()));
        } catch (Exception e) {
            log.warn("情报已保存，刷新情报列表失败 (platform={}, id={})", normPlatform, id, e);
            body.put("message", "情报已保存，暂时无法刷新列表，可稍后重试");
        }
        if (Boolean.TRUE.equals(req.getTriggerReeval())) {
            body.put("reevalQueued", false);
            try {
                JobAnalysisQueueService.EnqueueResult enq = analysisQueueService.enqueueJobs(normPlatform, List.of(id), false, req.getTrackId());
                boolean queued = !enq.queuedTasks().isEmpty();
                body.put("reevalQueued", queued);
                body.put("reevalTasks", enq.queuedTasks());
                body.put("message", queued ? "已保存一手情报，并已加入 AI 增量重评队列"
                        : enq.skippedDuplicateCount() > 0 ? "情报已保存。若当前研判尚未读到这条情报，完成后可再点重评"
                        : "情报已保存，但未能加入重评队列（" + enq.message() + "），可稍后单独点重评");
            } catch (IllegalArgumentException | IllegalStateException e) {
                body.put("message", "情报已保存，但重评入队失败（" + e.getMessage() + "），可稍后单独点重评");
            } catch (Exception e) {
                log.warn("情报已保存，重评入队失败 (platform={}, id={})", normPlatform, id, e);
                body.put("message", "情报已保存，但重评入队失败，可稍后单独点重评");
            }
        }
        return ResponseEntity.ok(body);
    }

    @PutMapping("/intel/{intelId}")
    public ResponseEntity<Map<String, Object>> updateIntelLog(
            @PathVariable Long intelId,
            @RequestBody IntelUpsertRequest req
    ) {
        try {
            JobIntelLogDto updated = jobIntelService.updateIntelLog(intelId, req);
            return ResponseEntity.ok(Map.of("success", true, "log", updated, "message", "已更新情报记录"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("更新一手情报失败: intelId={}", intelId, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "更新情报记录失败"));
        }
    }

    @DeleteMapping("/intel/{intelId}")
    public ResponseEntity<Map<String, Object>> deleteIntelLog(@PathVariable Long intelId) {
        try {
            boolean deleted = jobIntelService.deleteIntelLog(intelId);
            if (!deleted) {
                return ResponseEntity.badRequest().body(Map.of("success", false, "message", "情报记录不存在或已删除"));
            }
            return ResponseEntity.ok(Map.of("success", true, "message", "已删除该条情报"));
        } catch (Exception e) {
            log.error("删除一手情报失败: intelId={}", intelId, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "删除情报失败"));
        }
    }

    @PostMapping("/intel/images")
    public ResponseEntity<Map<String, Object>> uploadIntelImage(@RequestParam("file") MultipartFile file) {
        try {
            if (file == null || file.isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请选择要粘贴或上传的图片"));
            }
            IntelImageDto saved = jobIntelService.saveUploadedImage(
                    file.getBytes(), file.getOriginalFilename(), file.getContentType());
            return ResponseEntity.ok(Map.of("success", true, "image", saved));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("上传情报截图失败", e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "上传情报截图失败"));
        }
    }

    @GetMapping("/intel/images/{fileName}")
    public ResponseEntity<Resource> getIntelImage(@PathVariable String fileName) {
        try {
            JobIntelService.LoadedIntelImage loaded = jobIntelService.loadImageFile(fileName);
            if (loaded == null) {
                return ResponseEntity.notFound().build();
            }
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(loaded.mimeType()))
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .body(new FileSystemResource(loaded.path()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @DeleteMapping("/intel/images/{fileName}")
    public ResponseEntity<Map<String, Object>> deleteDraftIntelImage(@PathVariable String fileName) {
        boolean deleted = jobIntelService.deleteDraftImage(fileName);
        return ResponseEntity.ok(Map.of("success", true, "deleted", deleted));
    }

    @PostMapping("/intel/extract-images")
    public ResponseEntity<Map<String, Object>> extractIntelFromImages(@RequestBody Map<String, List<String>> req) {
        try {
            List<String> fileNames = req != null ? req.get("fileNames") : null;
            String text = jobIntelService.extractTextFromImages(fileNames);
            return ResponseEntity.ok(Map.of("success", true, "text", text, "message", "已从截图提取关键信息并自动脱敏"));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("AI 识别情报截图失败", e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "识别截图失败")
            ));
        }
    }

    @PostMapping("/{platform}/jobs/{id}/intel/reeval")
    public ResponseEntity<Map<String, Object>> triggerIntelReeval(
            @PathVariable String platform,
            @PathVariable Long id,
            @RequestParam(required = false) Long trackId
    ) {
        try {
            String normPlatform = ScoringModels.normalizePlatform(platform);
            JobAnalysisQueueService.EnqueueResult enq = analysisQueueService.enqueueJobs(
                    normPlatform, List.of(id), false, trackId);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put("reevalQueued", !enq.queuedTasks().isEmpty());
            body.put("queuedTasks", enq.queuedTasks());
            body.put("skippedDuplicateCount", enq.skippedDuplicateCount());
            body.put("message", !enq.queuedTasks().isEmpty()
                    ? "已加入 AI 增量重评队列，完成后将自动生成前后分差对比"
                    : enq.skippedDuplicateCount() > 0 ? "当前研判仍在进行。若完成后还有待应用情报，可以再次重评" : enq.message());
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("触发增量重评失败: platform={}, id={}", platform, id, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "触发增量重评失败"));
        }
    }

    // ==================== T-11：谈薪参考卡 & 「面试与 Offer」决策台 ====================

    @GetMapping("/{platform}/jobs/{id}/negotiation")
    public ResponseEntity<Map<String, Object>> getNegotiationCard(
            @PathVariable String platform,
            @PathVariable Long id,
            @RequestParam(required = false) Long trackId
    ) {
        try {
            NegotiationCardDto card = offerDecisionService.buildNegotiationCard(platform, id, trackId);
            return ResponseEntity.ok(Map.of("success", true, "card", card));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("计算谈薪参考卡失败: platform={}, id={}", platform, id, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "计算谈薪参考失败"));
        }
    }

    @PostMapping("/{platform}/jobs/{id}/negotiation/ai-advice")
    public ResponseEntity<Map<String, Object>> generateAiNegotiationAdvice(
            @PathVariable String platform,
            @PathVariable Long id,
            @RequestParam(required = false) Long trackId
    ) {
        try {
            AiNegotiationAdviceDto advice = offerDecisionService.generateAiNegotiationAdvice(platform, id, trackId);
            return ResponseEntity.ok(Map.of("success", true, "advice", advice, "message", "已生成 AI 谈薪策略与话术"));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("生成 AI 谈薪策略失败: platform={}, id={}", platform, id, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "生成 AI 谈薪策略失败，请稍后重试"));
        }
    }

    @GetMapping("/offers/workspace")
    public ResponseEntity<Map<String, Object>> getOfferWorkspace(
            @RequestParam(required = false, defaultValue = "ALL") String stage
    ) {
        try {
            OfferWorkspaceResponse data = offerDecisionService.getOfferWorkspace(stage);
            return ResponseEntity.ok(Map.of("success", true, "workspace", data));
        } catch (Exception e) {
            log.error("加载面试与 Offer 工作台失败", e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "加载工作台失败"));
        }
    }

    @PostMapping("/offers/workspace/{platform}/{id}/join")
    public ResponseEntity<Map<String, Object>> joinOfferWorkspace(@PathVariable String platform, @PathVariable Long id) {
        try {
            return ResponseEntity.ok(Map.of("success", true, "tracker", applicationTrackerService.joinJobTracker(platform, id)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("加入面试与 Offer 跟进失败: platform={}, id={}", platform, id, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "加入跟进失败"));
        }
    }

    @DeleteMapping("/offers/workspace/{platform}/{id}")
    public ResponseEntity<Map<String, Object>> removeFromOfferWorkspace(
            @PathVariable String platform,
            @PathVariable Long id,
            @RequestParam(required = false, defaultValue = "false") boolean purgeIntel
    ) {
        try {
            Map<String, Object> res = offerDecisionService.removeFromWorkspace(platform, id, purgeIntel);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.putAll(res);
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("移出面试与 Offer 跟进失败: platform={}, id={}, purgeIntel={}", platform, id, purgeIntel, e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "移出跟进失败"));
        }
    }

    @GetMapping("/offers/candidates")
    public ResponseEntity<Map<String, Object>> searchCandidates(
            @RequestParam(required = false, defaultValue = "") String keyword,
            @RequestParam(required = false, defaultValue = "20") int limit,
            @RequestParam(required = false, defaultValue = "false") boolean onlyRemoved
    ) {
        try {
            OfferDecisionService.CandidateSearchResult res = offerDecisionService.searchCandidateJobsWithMeta(keyword, limit, onlyRemoved);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "items", res.items(),
                    "removedCount", res.removedCount()
            ));
        } catch (Exception e) {
            log.error("检索候选跟进岗位失败", e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "检索候选岗位失败"));
        }
    }

    @PostMapping("/offers/compare")
    public ResponseEntity<Map<String, Object>> compareOffers(@RequestBody OfferCompareRequest req) {
        try {
            OfferCompareResponse resp = offerDecisionService.compareOffers(req);
            return ResponseEntity.ok(Map.of("success", true, "comparison", resp));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("多 Offer 横向对比失败", e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "生成横向对比失败"));
        }
    }
}
