package com.zeqi.application.notification.controller;

import com.zeqi.application.notification.dto.NotificationModels.*;
import com.zeqi.application.notification.service.NotificationDispatchService;
import com.zeqi.application.notification.service.NotificationDispatchService.PolicyConflictException;
import com.zeqi.application.notification.service.NotificationRhythmService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M2-B 个人级多通道推送中心 REST API。
 */
@Slf4j
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationDispatchService dispatchService;
    private final NotificationRhythmService rhythmService;

    @GetMapping("/overview")
    public ResponseEntity<Map<String, Object>> getOverview(
            @RequestParam(defaultValue = "30") int logLimit
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        List<NotificationChannelDto> channels = dispatchService.listChannels();
        NotificationPolicyDto policy = dispatchService.readStoredPolicy();
        List<DeliveryLogDto> logs = dispatchService.listRecentLogs(logLimit);
        long enabledCount = channels.stream().filter(NotificationChannelDto::isEnabled).count();

        body.put("success", true);
        body.put("policy", policy);
        body.put("channels", channels);
        body.put("recentLogs", logs);
        body.put("enabledChannelCount", enabledCount);
        body.put("totalChannelCount", channels.size());
        return ResponseEntity.ok(body);
    }

    @PutMapping("/policy")
    public ResponseEntity<Map<String, Object>> updatePolicy(@RequestBody NotificationPolicyDto req) {
        try {
            NotificationPolicyDto saved = dispatchService.updatePolicy(req);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "policy", saved,
                    "message", "推送节奏与防打扰策略已保存"
            ));
        } catch (PolicyConflictException e) {
            return ResponseEntity.status(409).body(Map.of(
                    "success", false, "policy", e.currentPolicy(), "message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("保存推送策略失败", e);
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "保存提醒规则失败，请重试"));
        }
    }

    @PostMapping("/channels")
    public ResponseEntity<Map<String, Object>> createChannel(@RequestBody ChannelUpsertRequest req) {
        try {
            NotificationChannelDto created = dispatchService.createChannel(req);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "channel", created,
                    "message", "推送通道已添加"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("新增推送通道失败: {}", e.getClass().getSimpleName());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "保存推送通道失败"));
        }
    }

    @PutMapping("/channels/{id}")
    public ResponseEntity<Map<String, Object>> updateChannel(
            @PathVariable Long id,
            @RequestBody ChannelUpsertRequest req
    ) {
        try {
            NotificationChannelDto updated = dispatchService.updateChannel(id, req);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "channel", updated,
                    "message", "推送通道配置已更新"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("更新推送通道失败 (id={}): {}", id, e.getClass().getSimpleName());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "更新推送通道失败"));
        }
    }

    @PostMapping("/channels/{id}/toggle")
    public ResponseEntity<Map<String, Object>> toggleChannel(
            @PathVariable Long id,
            @RequestBody Map<String, Object> body
    ) {
        try {
            boolean enabled = Boolean.TRUE.equals(body != null ? body.get("enabled") : null);
            NotificationChannelDto updated = dispatchService.toggleChannel(id, enabled);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "channel", updated,
                    "message", enabled ? "已启用该通道" : "已停用该通道"
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.error("切换推送通道状态失败 (id={})", id, e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "切换推送通道状态失败")
            ));
        }
    }

    @DeleteMapping("/channels/{id}")
    public ResponseEntity<Map<String, Object>> deleteChannel(@PathVariable Long id) {
        try {
            boolean removed = dispatchService.deleteChannel(id);
            if (!removed) {
                return ResponseEntity.badRequest().body(Map.of("success", false, "message", "通道不存在或已删除"));
            }
            return ResponseEntity.ok(Map.of("success", true, "message", "已删除该推送通道"));
        } catch (Exception e) {
            log.error("删除推送通道失败 (id={})", id, e);
            return ResponseEntity.internalServerError().body(Map.of(
                    "success", false,
                    "message", com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "删除推送通道失败")
            ));
        }
    }

    @PostMapping("/channels/test")
    public ResponseEntity<Map<String, Object>> testChannel(@RequestBody ChannelTestRequest req) {
        SendResult res = dispatchService.testChannel(req);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", res.success());
        body.put("message", res.message());
        return res.success() ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
    }

    @GetMapping("/digest/preview")
    public ResponseEntity<Map<String, Object>> previewDigest() {
        DigestPreviewDto preview = rhythmService.previewDailyDigest();
        return ResponseEntity.ok(Map.of("success", true, "digest", preview));
    }

    @PostMapping("/digest/send-now")
    public ResponseEntity<Map<String, Object>> sendDigestNow() {
        DispatchSummary summary = rhythmService.sendDailyDigestNow();
        Map<String, Object> body = new LinkedHashMap<>();
        boolean ok = !summary.isSkipped() && summary.getSentChannels() > 0;
        body.put("success", ok);
        body.put("summary", summary);
        body.put("message", summary.getMessage());
        return ok ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
    }

    @GetMapping("/logs")
    public ResponseEntity<Map<String, Object>> listLogs(@RequestParam(defaultValue = "30") int limit) {
        return ResponseEntity.ok(Map.of(
                "success", true,
                "logs", dispatchService.listRecentLogs(limit)
        ));
    }
}
