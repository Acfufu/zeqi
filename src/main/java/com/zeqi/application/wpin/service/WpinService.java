package com.zeqi.application.wpin.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.mapper.JobTrackMapper;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.scoring.service.OverseasLocationCatalog;
import com.zeqi.application.scoring.service.OverseasRiskTagDetector;
import com.zeqi.application.scoring.service.ScoringWriteLock;
import com.zeqi.application.service.BossService;
import com.zeqi.application.wpin.dto.WpinModels.WpinConfigDto;
import com.zeqi.application.wpin.entity.WpinConfigEntity;
import com.zeqi.application.wpin.entity.WpinJobEntity;
import com.zeqi.application.wpin.mapper.WpinConfigMapper;
import com.zeqi.application.wpin.mapper.WpinJobMapper;
import com.zeqi.worker.utils.CollectionLimitPolicy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * M6：外聘网（wpin）配置与岗位存储服务。
 * <p>
 * 工程红线：
 * 1. 复扫老岗位仅刷新观测字段与补齐详情，严禁修改 updated_at（防止污染投递计数）；
 * 2. 0-Key 自动运行 OverseasRiskTagDetector 写入驻外防坑标签；
 * 3. 水位闸默认关闭（0），支持按需开启；详情预算默认保守（单轮 15 / 每日 60）以降低阿里云滑块触发概率。
 */
@Slf4j
@Service
@DependsOn("scoringSchemaInitializer")
public class WpinService {

    public static final long CONFIG_ROW_ID = 1L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final WpinJobMapper jobMapper;
    private final WpinConfigMapper configMapper;
    private final JobTrackMapper jobTrackMapper;

    @Autowired
    public WpinService(
            @Autowired(required = false) WpinJobMapper jobMapper,
            @Autowired(required = false) WpinConfigMapper configMapper,
            @Autowired(required = false) JobTrackMapper jobTrackMapper
    ) {
        this.jobMapper = jobMapper;
        this.configMapper = configMapper;
        this.jobTrackMapper = jobTrackMapper;
    }

    public record UpsertOutcome(WpinJobEntity entity, boolean insertedNew) {}

    public WpinConfigDto getConfig() {
        if (configMapper == null) return WpinConfigDto.builder().build();
        WpinConfigEntity row = configMapper.selectById(CONFIG_ROW_ID);
        if (row == null) return WpinConfigDto.builder().build();
        String today = LocalDate.now().toString();
        int dailyUsed = today.equals(row.getDailyDetailDate()) && row.getDailyDetailUsed() != null
                ? Math.max(0, row.getDailyDetailUsed()) : 0;
        int limit = normalizeWpinWaterlineLimit(row.getPendingQueueLimit());
        int resume = limit > 0
                ? CollectionLimitPolicy.clampPendingQueueResumeLimit(row.getPendingQueueResumeLimit(), limit)
                : 0;
        return WpinConfigDto.builder()
                .monitorEnabled(Integer.valueOf(1).equals(row.getMonitorEnabled()))
                .monitorIntervalMinutes(clampInt(row.getMonitorIntervalMinutes(), 120, 30, 1440))
                .monitorActiveHours(isNonBlank(row.getMonitorActiveHours()) ? row.getMonitorActiveHours().trim() : "08:00-23:00")
                .keywords(parseStringList(row.getKeywordsJson()))
                .targetRegions(parseStringList(row.getTargetRegionsJson()))
                .maxJobsPerKeyword(clampInt(row.getMaxJobsPerKeyword(), 40, 10, 200))
                .detailBudgetPerRun(clampInt(row.getDetailBudgetPerRun(), 15, 0, 60))
                .dailyDetailBudget(clampInt(row.getDailyDetailBudget(), 60, 0, 200))
                .dailyDetailUsed(dailyUsed)
                .dailyDetailDate(today)
                .pendingQueueLimit(limit)
                .pendingQueueResumeLimit(resume)
                .build();
    }

    public WpinConfigDto saveConfig(WpinConfigDto req) {
        WpinConfigDto in = req != null ? req : WpinConfigDto.builder().build();
        int interval = clampInt(in.getMonitorIntervalMinutes(), 120, 30, 1440);
        String activeHours = isNonBlank(in.getMonitorActiveHours()) ? in.getMonitorActiveHours().trim() : "08:00-23:00";
        List<String> keywords = cleanList(in.getKeywords(), 12);
        List<String> regions = cleanList(in.getTargetRegions(), 12);
        int maxJobs = clampInt(in.getMaxJobsPerKeyword(), 40, 10, 200);
        int perRun = clampInt(in.getDetailBudgetPerRun(), 15, 0, 60);
        int dailyBudget = clampInt(in.getDailyDetailBudget(), 60, 0, 200);
        int limit = normalizeWpinWaterlineLimit(in.getPendingQueueLimit());
        int resume = limit > 0
                ? CollectionLimitPolicy.clampPendingQueueResumeLimit(in.getPendingQueueResumeLimit(), limit)
                : 0;

        if (configMapper != null) {
            ScoringWriteLock.LOCK.lock();
            try {
                WpinConfigEntity existing = configMapper.selectById(CONFIG_ROW_ID);
                WpinConfigEntity row = existing != null ? existing : new WpinConfigEntity();
                row.setId(CONFIG_ROW_ID);
                row.setMonitorEnabled(in.isMonitorEnabled() ? 1 : 0);
                row.setMonitorIntervalMinutes(interval);
                row.setMonitorActiveHours(activeHours);
                row.setKeywordsJson(writeJson(keywords));
                row.setTargetRegionsJson(writeJson(regions));
                row.setMaxJobsPerKeyword(maxJobs);
                row.setDetailBudgetPerRun(perRun);
                row.setDailyDetailBudget(dailyBudget);
                row.setPendingQueueLimit(limit);
                row.setPendingQueueResumeLimit(resume);
                row.setUpdatedAt(LocalDateTime.now());
                if (existing == null) {
                    row.setDailyDetailUsed(0);
                    row.setDailyDetailDate(LocalDate.now().toString());
                    configMapper.insert(row);
                } else {
                    configMapper.updateById(row);
                }
            } finally {
                ScoringWriteLock.LOCK.unlock();
            }
        }
        return getConfig();
    }

    public long countTodayDeliveredJobs() {
        if (jobMapper == null) return 0;
        LocalDateTime start = LocalDate.now().atStartOfDay();
        return jobMapper.selectCount(new QueryWrapper<WpinJobEntity>()
                .eq("delivery_status", "已投递")
                .ge("delivered_at", start)
                .lt("delivered_at", start.plusDays(1)));
    }

    public int remainingDailyDetailBudget() {
        WpinConfigDto cfg = getConfig();
        return Math.max(0, cfg.getDailyDetailBudget() - cfg.getDailyDetailUsed());
    }

    public void recordDetailAttempts(int count) {
        if (configMapper == null || count <= 0) return;
        String today = LocalDate.now().toString();
        ScoringWriteLock.LOCK.lock();
        try {
            WpinConfigEntity row = configMapper.selectById(CONFIG_ROW_ID);
            if (row == null) {
                row = new WpinConfigEntity();
                row.setId(CONFIG_ROW_ID);
                row.setMonitorEnabled(0);
                row.setMonitorIntervalMinutes(120);
                row.setMonitorActiveHours("08:00-23:00");
                row.setKeywordsJson("[]");
                row.setTargetRegionsJson("[]");
                row.setMaxJobsPerKeyword(40);
                row.setDetailBudgetPerRun(15);
                row.setDailyDetailBudget(60);
                row.setDailyDetailUsed(count);
                row.setDailyDetailDate(today);
                row.setPendingQueueLimit(0);
                row.setPendingQueueResumeLimit(0);
                row.setUpdatedAt(LocalDateTime.now());
                configMapper.insert(row);
                return;
            }
            int current = today.equals(row.getDailyDetailDate()) && row.getDailyDetailUsed() != null
                    ? row.getDailyDetailUsed() : 0;
            row.setDailyDetailDate(today);
            row.setDailyDetailUsed(current + count);
            row.setUpdatedAt(LocalDateTime.now());
            configMapper.updateById(row);
        } finally {
            ScoringWriteLock.LOCK.unlock();
        }
    }

    public record KeywordTask(String keyword, List<Long> trackIds) {}

    /**
     * 解析本轮要采集的关键词（优先使用绑定了 wpin 的活跃求职方向，加上用户在「平台配置」中自填关键词）。
     */
    public List<KeywordTask> resolveKeywordTasks(Long explicitTrackId) {
        LinkedHashMap<String, KeywordTask> dedup = new LinkedHashMap<>();
        List<Long> boundTrackIds = new ArrayList<>();
        if (jobTrackMapper != null) {
            try {
                List<JobTrackEntity> tracks = jobTrackMapper.selectList(
                        new QueryWrapper<JobTrackEntity>().eq("enabled", 1).orderByAsc("priority", "id"));
                if (tracks != null) {
                    for (JobTrackEntity t : tracks) {
                        if (t == null || t.getId() == null) continue;
                        if (explicitTrackId != null && !explicitTrackId.equals(t.getId())) continue;
                        List<String> plats = JobTrackService.parseStringList(t.getPlatformsJson());
                        if (explicitTrackId == null && !plats.contains(ScoringModels.PLATFORM_WPIN)) continue;
                        boundTrackIds.add(t.getId());
                        for (String kw : JobTrackService.parseStringList(t.getSearchKeywordsJson())) {
                            if (isNonBlank(kw)) {
                                String keyword = kw.trim();
                                dedup.computeIfAbsent(keyword.toLowerCase(Locale.ROOT),
                                        ignored -> new KeywordTask(keyword, new ArrayList<>())).trackIds().add(t.getId());
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.debug("读取绑定外聘网的求职方向失败: {}", e.getMessage());
            }
        }
        if (explicitTrackId == null) {
            for (String kw : getConfig().getKeywords()) {
                if (isNonBlank(kw)) {
                    dedup.putIfAbsent(kw.trim().toLowerCase(Locale.ROOT), new KeywordTask(kw.trim(), List.of()));
                }
            }
        }
        // 若用户未配置任何关键词，留空关键词代表浏览外聘网最新综合出海岗位列表（受控分页）
        if (explicitTrackId != null && boundTrackIds.isEmpty()) return List.of();
        if (dedup.isEmpty()) {
            dedup.put("", new KeywordTask("", boundTrackIds));
        }
        return dedup.values().stream()
                .map(task -> new KeywordTask(task.keyword(), List.copyOf(new LinkedHashSet<>(task.trackIds()))))
                .toList();
    }

    public WpinJobEntity findByJobKey(String jobKey) {
        if (jobMapper == null || !isNonBlank(jobKey)) return null;
        return jobMapper.selectOne(new QueryWrapper<WpinJobEntity>().eq("job_key", jobKey.trim()));
    }

    /**
     * 插入或刷新外聘网岗位。
     * <p>
     * 严守工程红线 #4：老岗位复扫绝对不修改 updated_at（防止污染投递计数口径）。
     */
    public UpsertOutcome upsertJob(WpinJobEntity incoming, boolean detailFetched, List<Long> trackIds, String keyword) {
        if (jobMapper == null || incoming == null || !isNonBlank(incoming.getExternalJobId())) {
            return new UpsertOutcome(null, false);
        }
        String extId = incoming.getExternalJobId().trim();
        String jobKey = isNonBlank(incoming.getJobKey()) ? incoming.getJobKey().trim() : ("wpin:" + extId);
        LocalDateTime now = LocalDateTime.now();

        String region = isNonBlank(incoming.getCountryRegion())
                ? incoming.getCountryRegion().trim()
                : OverseasLocationCatalog.extractRegionLabel(incoming.getLocation(), incoming.getCompanyAddress());
        if (!isNonBlank(region) && isNonBlank(incoming.getLocation())) {
            region = incoming.getLocation().trim();
        }
        List<String> riskLabels = OverseasRiskTagDetector.extractLabels(
                OverseasRiskTagDetector.detect(
                        incoming.getJobName(),
                        incoming.getCompanyName(),
                        incoming.getJobDescription(),
                        incoming.getWelfareTagsJson(),
                        true
                )
        );
        String riskJson = writeJson(riskLabels);

        ScoringWriteLock.LOCK.lock();
        try {
            WpinJobEntity existing = findByJobKey(jobKey);
            if (existing == null) {
                incoming.setJobKey(jobKey);
                incoming.setExternalJobId(extId);
                incoming.setCountryRegion(region);
                incoming.setRiskFlagsJson(riskJson);
                if (!isNonBlank(incoming.getDeliveryStatus())) incoming.setDeliveryStatus("未投递");
                incoming.setFirstSeenAt(now);
                incoming.setLastSeenAt(now);
                incoming.setSeenCount(1);
                incoming.setObservationStatus(BossService.OBS_ACTIVE);
                incoming.setUserIgnored(0);
                incoming.setUserArchived(0);
                incoming.setIsBaseline(0);
                incoming.setSourceType("KEYWORD");
                if (detailFetched) incoming.setLastDetailFetchedAt(now);
                if (isNonBlank(keyword)) incoming.setSearchKeywords(keyword.trim());
                incoming.setTrackIdsJson(mergeTrackIdJson(null, trackIds));
                incoming.setCreatedAt(now);
                incoming.setUpdatedAt(now);
                jobMapper.insert(incoming);
                return new UpsertOutcome(incoming, true);
            }

            // 复扫老岗：仅刷新观测字段与补全详情字段，严禁修改 updated_at！
            int nextSeen = (existing.getSeenCount() != null ? existing.getSeenCount() : 1) + 1;
            String mergedTrackIds = mergeTrackIdJson(existing.getTrackIdsJson(), trackIds);
            String mergedKeywords = mergeKeywords(existing.getSearchKeywords(), keyword);
            String bestDesc = isNonBlank(incoming.getJobDescription())
                    ? incoming.getJobDescription().trim() : existing.getJobDescription();
            String bestWelfare = isNonBlank(incoming.getWelfareTagsJson()) && !"[]".equals(incoming.getWelfareTagsJson())
                    ? incoming.getWelfareTagsJson() : existing.getWelfareTagsJson();
            List<String> updatedRisks = OverseasRiskTagDetector.extractLabels(
                    OverseasRiskTagDetector.detect(
                            firstNonBlank(incoming.getJobName(), existing.getJobName()),
                            firstNonBlank(incoming.getCompanyName(), existing.getCompanyName()),
                            bestDesc,
                            bestWelfare,
                            true
                    )
            );

            UpdateWrapper<WpinJobEntity> uw = new UpdateWrapper<WpinJobEntity>()
                    .eq("id", existing.getId())
                    .set("last_seen_at", now)
                    .set("seen_count", nextSeen)
                    .set("observation_status", BossService.OBS_ACTIVE)
                    .set("risk_flags_json", writeJson(updatedRisks))
                    .set(isNonBlank(incoming.getSalary()), "salary", incoming.getSalary())
                    .set(isNonBlank(incoming.getLocation()), "location", incoming.getLocation())
                    .set(isNonBlank(region), "country_region", region)
                    .set(isNonBlank(incoming.getExperience()), "experience", incoming.getExperience())
                    .set(isNonBlank(incoming.getDegree()), "degree", incoming.getDegree())
                    .set(isNonBlank(incoming.getIndustry()), "industry", incoming.getIndustry())
                    .set(isNonBlank(incoming.getCompanyScale()), "company_scale", incoming.getCompanyScale())
                    .set(isNonBlank(incoming.getCompanyAddress()), "company_address", incoming.getCompanyAddress())
                    .set(isNonBlank(incoming.getJobDescription()), "job_description", incoming.getJobDescription())
                    .set(isNonBlank(incoming.getVisaSupport()), "visa_support", incoming.getVisaSupport())
                    .set(isNonBlank(bestWelfare), "welfare_tags_json", bestWelfare)
                    .set(isNonBlank(incoming.getSourceUrl()), "source_url", incoming.getSourceUrl())
                    .set(isNonBlank(incoming.getPublishedAt()), "published_at", incoming.getPublishedAt())
                    .set(detailFetched, "last_detail_fetched_at", now)
                    .set(mergedTrackIds != null, "track_ids_json", mergedTrackIds)
                    .set(mergedKeywords != null, "search_keywords", mergedKeywords);
            jobMapper.update(null, uw);

            existing.setLastSeenAt(now);
            existing.setSeenCount(nextSeen);
            existing.setObservationStatus(BossService.OBS_ACTIVE);
            if (isNonBlank(incoming.getJobDescription())) existing.setJobDescription(incoming.getJobDescription());
            if (detailFetched) existing.setLastDetailFetchedAt(now);
            return new UpsertOutcome(existing, false);
        } finally {
            ScoringWriteLock.LOCK.unlock();
        }
    }

    public static int normalizeWpinWaterlineLimit(Integer raw) {
        if (raw == null || raw <= 0) return 0;
        return CollectionLimitPolicy.clampPendingQueueLimit(raw);
    }

    public static List<String> parseStringList(String json) {
        if (!isNonBlank(json)) return new ArrayList<>();
        try {
            return MAPPER.readValue(json.trim(), new TypeReference<>() {});
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static String writeJson(List<String> list) {
        try {
            return MAPPER.writeValueAsString(list != null ? list : List.of());
        } catch (Exception e) {
            return "[]";
        }
    }

    private static String mergeTrackIdJson(String existingJson, List<Long> trackIds) {
        if (trackIds.isEmpty()) return null;
        LinkedHashSet<Long> set = new LinkedHashSet<>(JobTrackService.parseTrackIds(existingJson));
        set.addAll(trackIds);
        try {
            return MAPPER.writeValueAsString(new ArrayList<>(set));
        } catch (Exception e) {
            return null;
        }
    }

    private static String mergeKeywords(String existing, String incoming) {
        if (!isNonBlank(incoming)) return null;
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (isNonBlank(existing)) {
            for (String p : existing.split("[,，\\s]+")) {
                if (!p.isBlank()) set.add(p.trim());
            }
        }
        set.add(incoming.trim());
        return String.join(",", set);
    }

    private static List<String> cleanList(List<String> in, int maxItems) {
        if (in == null || in.isEmpty()) return List.of();
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String s : in) {
            if (isNonBlank(s)) {
                set.add(s.trim());
                if (set.size() >= maxItems) break;
            }
        }
        return new ArrayList<>(set);
    }

    private static int clampInt(Integer val, int def, int min, int max) {
        int v = val != null ? val : def;
        return Math.max(min, Math.min(max, v));
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (isNonBlank(v)) return v.trim();
        }
        return null;
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
