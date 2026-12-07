package com.zeqi.application.scoring.controller;

import com.zeqi.application.scoring.dto.JobTrackModels;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.dto.SkillCatalogModels.*;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.scoring.service.PreScreenScoringService;
import com.zeqi.application.scoring.service.PreferenceProfileService;
import com.zeqi.application.scoring.service.SkillCatalogService;
import com.zeqi.application.scoring.service.SkillDiscoveryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T-20：跨行业技能词库透明化、个人定制管理、词包导入导出与本地 JD 新词发现 REST 接口。
 */
@Slf4j
@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/skill-catalog")
@RequiredArgsConstructor
public class SkillCatalogController {

    private final SkillCatalogService skillCatalogService;
    private final SkillDiscoveryService skillDiscoveryService;
    private final PreScreenScoringService preScreenScoringService;
    private final PreferenceProfileService preferenceProfileService;

    @Autowired(required = false)
    private JobTrackService jobTrackService;

    /**
     * 获取当前生效的跨行业技能词库列表与大类统计
     */
    @GetMapping
    public ResponseEntity<SkillCatalogResponse> getCatalog(
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "q", required = false) String query
    ) {
        return ResponseEntity.ok(skillCatalogService.getCatalog(category, status, query));
    }

    /**
     * 新增自定义技能词条或更新已有词条
     */
    @PostMapping("/entries")
    public ResponseEntity<Map<String, Object>> upsertEntry(@RequestBody UpsertSkillRequest request) {
        try {
            SkillCatalogEntryDto saved = skillCatalogService.upsertEntry(request);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("entry", saved);
            resp.put("summary", skillCatalogService.getCatalog(null, null, null).getSummary());
            resp.put("message", "已保存技能词条「" + saved.getCanonical() + "」，行情统计与匹配规则已即时生效");
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * 编辑指定词条（支持对内置词条改名/改大类/扩充同义别名）
     */
    @PutMapping("/entries/{skillKey}")
    public ResponseEntity<Map<String, Object>> updateEntry(
            @PathVariable("skillKey") String skillKey,
            @RequestBody UpsertSkillRequest request
    ) {
        try {
            if (request == null) request = new UpsertSkillRequest();
            request.setSkillKey(skillKey);
            SkillCatalogEntryDto saved = skillCatalogService.upsertEntry(request);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("entry", saved);
            resp.put("summary", skillCatalogService.getCatalog(null, null, null).getSummary());
            resp.put("message", "已更新技能词条「" + saved.getCanonical() + "」");
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * 启用或停用指定技能词条（停用后不再参与行情聚合、简历提取与别名匹配，可随时恢复）
     */
    @PatchMapping("/entries/{skillKey}/toggle")
    public ResponseEntity<Map<String, Object>> toggleEntry(
            @PathVariable("skillKey") String skillKey,
            @RequestBody ToggleSkillRequest request
    ) {
        try {
            boolean enabled = request != null && request.isEnabled();
            SkillCatalogEntryDto saved = skillCatalogService.toggleEntry(skillKey, enabled);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("entry", saved);
            resp.put("summary", skillCatalogService.getCatalog(null, null, null).getSummary());
            resp.put("message", (enabled ? "已启用" : "已停用") + "「" + saved.getCanonical() + "」");
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * 内置词条：恢复默认配置；自定义词条：删除
     */
    @DeleteMapping("/entries/{skillKey}")
    public ResponseEntity<Map<String, Object>> deleteOrResetEntry(@PathVariable("skillKey") String skillKey) {
        try {
            boolean isBuiltin = skillKey != null && skillKey.startsWith("builtin:");
            SkillCatalogSummaryDto summary = skillCatalogService.deleteOrResetEntry(skillKey);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("summary", summary);
            resp.put("message", isBuiltin ? "已将该内置词条恢复为官方默认" : "已删除该自定义技能词条");
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * 将一个或多个同义简称归并到指定已有词条
     */
    @PostMapping("/merge-aliases")
    public ResponseEntity<Map<String, Object>> mergeAliases(@RequestBody MergeAliasesRequest request) {
        try {
            SkillCatalogEntryDto saved = skillCatalogService.mergeAliases(request);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("entry", saved);
            resp.put("summary", skillCatalogService.getCatalog(null, null, null).getSummary());
            resp.put("message", "已将同义词归并至「" + saved.getCanonical() + "」");
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * 一键恢复默认词库
     */
    @PostMapping("/reset")
    public ResponseEntity<Map<String, Object>> resetAll(@RequestBody(required = false) ResetAllRequest request) {
        try {
            boolean keepCustom = request == null || request.isKeepCustom();
            SkillCatalogSummaryDto summary = skillCatalogService.resetAll(keepCustom);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("summary", summary);
            resp.put("message", keepCustom
                    ? "已将所有内置词条恢复为官方默认（保留你的自定义词条）"
                    : "已恢复纯净官方默认词库并清空个人自定义词条");
            return ResponseEntity.ok(resp);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * 导出技能词包（JSON）
     */
    @GetMapping("/export")
    public ResponseEntity<SkillPackDto> exportPack(
            @RequestParam(value = "scope", defaultValue = "custom") String scope,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "packName", required = false) String packName
    ) {
        return ResponseEntity.ok(skillCatalogService.exportPack(scope, category, packName));
    }

    /**
     * 预览或正式导入技能词包（JSON）
     */
    @PostMapping("/import")
    public ResponseEntity<Map<String, Object>> importPack(@RequestBody SkillPackImportRequest request) {
        try {
            SkillPackImportResponse res = skillCatalogService.importPack(request);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put("result", res);
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * 从本地已采集 JD 中按需发现候选新技能词（0-Key 规则 / 可选 AI 提炼）
     */
    @PostMapping("/discover")
    public ResponseEntity<SkillDiscoveryResponse> discover(@RequestBody(required = false) SkillDiscoveryRequest request) {
        try {
            return ResponseEntity.ok(skillDiscoveryService.discoverFromLocalJobs(request));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(SkillDiscoveryResponse.builder()
                    .success(false).message(e.getMessage()).build());
        }
    }

    /**
     * 批量确认收录候选新词或归并为已有词的别名
     */
    @PostMapping("/discover/apply")
    public ResponseEntity<Map<String, Object>> applyDiscoveries(@RequestBody BatchApplyDiscoveryRequest request) {
        try {
            BatchApplyDiscoveryResponse res = skillCatalogService.batchApplyDiscoveries(request);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put("result", res);
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * 词库调整后，一键 0-Token 重算所有启用求职方向的四平台 10 维规则初筛分
     */
    @PostMapping("/recalculate")
    public ResponseEntity<Map<String, Object>> recalculateAllTracks() {
        int totalJobs = 0;
        int trackCount = 0;
        if (jobTrackService != null) {
            List<JobTrackModels.JobTrackDto> tracks = jobTrackService.listTracks(null);
            for (JobTrackModels.JobTrackDto t : tracks) {
                if (t.getId() == null) continue;
                PreferenceProfileDto profile = jobTrackService.getProfileForTrack(t.getId());
                totalJobs += preScreenScoringService.rescoreAllPlatforms(profile, t.getId());
                trackCount++;
            }
        }
        if (trackCount == 0) {
            PreferenceProfileDto profile = preferenceProfileService.getOrCreateActiveProfile();
            totalJobs = preScreenScoringService.rescoreAllPlatforms(profile, JobTrackModels.DEFAULT_TRACK_ID);
            trackCount = 1;
        }
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("success", true);
        resp.put("trackCount", trackCount);
        resp.put("recalculatedCount", totalJobs);
        resp.put("message", String.format("已按最新词库完成 %d 个求职方向、共 %d 岗次全平台规则初筛重算（0 Token）", trackCount, totalJobs));
        return ResponseEntity.ok(resp);
    }
}
