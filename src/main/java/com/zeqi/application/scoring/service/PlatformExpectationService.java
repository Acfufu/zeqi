package com.zeqi.application.scoring.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.zeqi.application.entity.BossConfigEntity;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.entity.Job51ConfigEntity;
import com.zeqi.application.entity.LiepinConfigEntity;
import com.zeqi.application.entity.ZhilianConfigEntity;
import com.zeqi.application.scoring.dto.JobTrackModels;
import com.zeqi.application.scoring.dto.PlatformExpectationModels.*;
import static com.zeqi.application.scoring.dto.PlatformExpectationModels.*;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.entity.PlatformExpectationBindingEntity;
import com.zeqi.application.scoring.entity.PlatformExpectationSyncStateEntity;
import com.zeqi.application.scoring.mapper.PlatformExpectationBindingMapper;
import com.zeqi.application.scoring.mapper.PlatformExpectationSyncStateMapper;
import com.zeqi.application.scoring.platform.CanonicalJob;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.Job51Service;
import com.zeqi.application.service.LiepinService;
import com.zeqi.application.service.ZhilianService;
import com.zeqi.worker.utils.CollectionLimitPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * T-18（P2）：跨平台自选求职期望管理与收藏同步核心服务。
 * <p>
 * 已拍板工程与体验原则（方案 A）：
 * 1. 登录后首次同步或距上次同步超过 6 小时自动静默刷新平台自选期望，不抢占运行中的采集任务；
 * 2. 首次探测到 ≥1 条平台期望时自动开启该平台 enable_expect_feed=1（后续若用户手动关闭，绝不再擅自打开）；
 * 3. 智能匹配已有轨道但不擅自新建一堆轨道：仅有单个默认主岗时自动预绑主岗，已有多轨道时仅在唯一高置信命中时自动预绑，
 *    其余新期望保留待归属并提供「一键建轨 / 下拉选轨」；
 * 4. 平台侧修改期望仅刷新本表元数据，绝不覆盖用户本地精调的 10 维权重或简历绑定；
 *    平台侧删除期望仅标 removed_on_platform=1 并停用采集，绝不删本地轨道或历史岗位/评分/笔记；
 * 5. 收藏同步采用两阶段：列表层全量 0 点击标 is_platform_favorite=1（绝不改 updated_at），
 *    单次最多补抓 15 条缺 JD 收藏岗且严格受当日共享详情总桶约束。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformExpectationService {

    public static final long AUTO_SYNC_COOLDOWN_HOURS = 6L;
    public static final int FAVORITE_MAX_DETAIL_BACKFILL_PER_SYNC = 15;
    private static final DateTimeFormatter DT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PlatformExpectationBindingMapper bindingMapper;
    private final PlatformExpectationSyncStateMapper syncStateMapper;

    @Autowired(required = false)
    private JobTrackService jobTrackService;

    @Autowired(required = false)
    private PreferenceProfileService preferenceProfileService;

    @Autowired(required = false)
    private PreScreenScoringService preScreenScoringService;

    @Autowired(required = false)
    private BossService bossService;

    @Autowired(required = false)
    private Job51Service job51Service;

    @Autowired(required = false)
    private LiepinService liepinService;

    @Autowired(required = false)
    private ZhilianService zhilianService;

    @Autowired(required = false)
    private List<PlatformExpectationProvider> expectationProviders = List.of();

    @Autowired(required = false)
    private List<PlatformFavoriteSyncer> favoriteSyncers = List.of();

    @Autowired(required = false)
    private PlatformCommFetcher commFetcher;

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    private final ConcurrentHashMap<String, AtomicBoolean> detectingByPlatform = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicBoolean> favSyncingByPlatform = new ConcurrentHashMap<>();

    // ==================== 单元测试注入钩子 ====================

    public void setJobTrackServiceForTesting(JobTrackService jobTrackService) {
        this.jobTrackService = jobTrackService;
    }

    public void setPreferenceProfileServiceForTesting(PreferenceProfileService preferenceProfileService) {
        this.preferenceProfileService = preferenceProfileService;
    }

    public void setPreScreenScoringServiceForTesting(PreScreenScoringService preScreenScoringService) {
        this.preScreenScoringService = preScreenScoringService;
    }

    public void setBossServiceForTesting(BossService bossService) {
        this.bossService = bossService;
    }

    public void setExpectationProvidersForTesting(List<PlatformExpectationProvider> providers) {
        this.expectationProviders = providers != null ? providers : List.of();
    }

    public void setFavoriteSyncersForTesting(List<PlatformFavoriteSyncer> syncers) {
        this.favoriteSyncers = syncers != null ? syncers : List.of();
    }

    public void setCommFetcherForTesting(PlatformCommFetcher commFetcher) {
        this.commFetcher = commFetcher;
    }

    // ==================== 查询与登录节流判断 ====================

    public boolean supportsExpectationDetection(String rawPlatform) {
        return findExpectationProvider(ScoringModels.normalizePlatform(rawPlatform)) != null;
    }

    public boolean supportsFavoriteSync(String rawPlatform) {
        return findFavoriteSyncer(ScoringModels.normalizePlatform(rawPlatform)) != null;
    }

    /**
     * 判断该平台在登录态就绪时是否需要静默自动同步自选期望：
     * 从未同步过，或距离上次成功同步已超过 6 小时。
     */
    public boolean shouldAutoSyncOnLogin(String rawPlatform) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        if (!supportsExpectationDetection(platform)) {
            return false;
        }
        PlatformExpectationSyncStateEntity state = syncStateMapper.selectById(platform);
        if (state == null || state.getLastSyncedAt() == null) {
            return true;
        }
        long elapsedHours = Duration.between(state.getLastSyncedAt(), LocalDateTime.now()).toHours();
        return elapsedHours >= AUTO_SYNC_COOLDOWN_HOURS;
    }

    public ExpectationOverviewResponse getOverview(String rawPlatform) {
        return buildOverview(ScoringModels.normalizePlatform(rawPlatform), false, null);
    }

    /**
     * 查询某平台下当前启用且未在平台移除的期望（按轨道过滤，供 Boss/多平台采集器消费）。
     */
    public List<PlatformExpectationBindingEntity> listActiveBindingsForExecution(String rawPlatform, Long trackId) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        QueryWrapper<PlatformExpectationBindingEntity> qw = new QueryWrapper<PlatformExpectationBindingEntity>()
                .eq("platform", platform)
                .eq("enabled", 1)
                .eq("removed_on_platform", 0)
                .orderByAsc("id");
        if (trackId != null) {
            qw.eq("track_id", trackId);
        }
        List<PlatformExpectationBindingEntity> rows = bindingMapper.selectList(qw);
        return rows != null ? rows : List.of();
    }

    // ==================== 探测与对账 ====================

    public ExpectationOverviewResponse detectAndSync(String rawPlatform, boolean autoTriggered) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        PlatformExpectationProvider provider = findExpectationProvider(platform);
        if (provider == null) {
            return buildOverview(platform, false, "该平台暂未接入自选期望自动探测");
        }
        if (autoTriggered && !shouldAutoSyncOnLogin(platform)) {
            return buildOverview(platform, false, "6 小时内已同步过平台自选期望，沿用本地缓存");
        }
        AtomicBoolean guard = detectingByPlatform.computeIfAbsent(platform, k -> new AtomicBoolean(false));
        if (!guard.compareAndSet(false, true)) {
            return buildOverview(platform, false, "正在同步该平台自选求职期望，请稍候");
        }
        try {
            ExpectationDetectionResult detected = provider.detectExpectations(platform);
            if (detected == null) {
                detected = ExpectationDetectionResult.ofError(platform, STATUS_ERROR, "未能读取到平台自选求职期望");
            }
            ReconcileOutcome outcome = reconcileDetectedExpectations(platform, detected);
            return buildOverview(platform, outcome.autoEnabledNow(), outcome.message());
        } catch (Exception e) {
            log.warn("探测平台 {} 自选求职期望异常: {}", platform, e.getMessage());
            recordSyncFailure(platform, STATUS_ERROR, "同步失败：" + (e.getMessage() != null ? e.getMessage() : "网络或页面异常"));
            return buildOverview(platform, false, "同步平台自选期望失败，请确认登录状态后重试");
        } finally {
            guard.set(false);
        }
    }

    public record ReconcileOutcome(boolean autoEnabledNow, int detectedCount, String message) {}

    /**
     * 核心对账逻辑（纯数据库操作，可独立单测）。
     * <p>
     * 方向中心化升级规则：
     * 1. 用户在招聘平台上提前选好的求职期望，默认自动导入为择栖可见可选的「求职方向（JobTrack）」；
     * 2. 跨平台同名方向自动归并至同一轨道并补充挂载当前平台，绝不重复建多份；
     * 3. 保留用户既有自定义方向（如 ai）不覆盖；若用户手动删除/关闭某导入方向（dismissed=1），下次同步绝不强行重建；
     * 4. 平台侧删除期望仅标 removed_on_platform=1 并停采，绝不删除本地方向与历史岗位。
     */
    public ReconcileOutcome reconcileDetectedExpectations(String rawPlatform, ExpectationDetectionResult result) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        if (result == null) {
            return new ReconcileOutcome(false, 0, "未返回探测结果");
        }
        String status = result.status() != null ? result.status() : STATUS_ERROR;
        if (!STATUS_SUCCESS.equals(status) && !STATUS_EMPTY.equals(status)) {
            recordSyncFailure(platform, status, result.message());
            return new ReconcileOutcome(false, 0, result.message());
        }

        List<DetectedExpectation> detected = dedupeDetected(result.expectations());
        if (result.expectations() == null || detected.isEmpty() != STATUS_EMPTY.equals(status)) {
            String message = "平台返回的期望列表无效，请稍后重试";
            recordSyncFailure(platform, STATUS_ERROR, message);
            return new ReconcileOutcome(false, 0, message);
        }
        LocalDateTime now = LocalDateTime.now();

        // 在进入绑定表写事务前，先完成自动建轨与跨平台挂载（避免 SQLite 嵌套写事务冲突）
        List<PlatformExpectationBindingEntity> existingBefore = bindingMapper.selectList(
                new QueryWrapper<PlatformExpectationBindingEntity>().eq("platform", platform)
        );
        record BindingSnapshot(Long id, Long trackId, LocalDateTime updatedAt) {
            BindingSnapshot(PlatformExpectationBindingEntity row) {
                this(row.getId(), row.getTrackId(), row.getUpdatedAt());
            }
        }
        Map<String, BindingSnapshot> bindingSnapshots = new HashMap<>();
        Map<String, PlatformExpectationBindingEntity> preExistingByExpectId = new LinkedHashMap<>();
        if (existingBefore != null) {
            for (PlatformExpectationBindingEntity row : existingBefore) {
                if (row.getExpectId() != null) {
                    String expectId = row.getExpectId().trim();
                    preExistingByExpectId.put(expectId, row);
                    bindingSnapshots.put(expectId, new BindingSnapshot(row));
                }
            }
        }

        List<JobTrackEntity> workingTracks = new ArrayList<>(loadTracks());
        Map<Long, JobTrackEntity> trackById = toTrackMap(workingTracks);

        record ResolvedImport(Long targetTrackId, Long migratedFromTrackId, boolean newlyCreatedTrack) {}
        Map<String, ResolvedImport> resolvedImports = new LinkedHashMap<>();
        int autoImportedTracks = 0;

        for (DetectedExpectation item : detected) {
            String expectId = item.expectId().trim();
            PlatformExpectationBindingEntity existing = preExistingByExpectId.get(expectId);
            if (existing != null && (Integer.valueOf(1).equals(existing.getDismissed())
                    || Integer.valueOf(1).equals(existing.getManualBound()))) {
                resolvedImports.put(expectId, new ResolvedImport(null, null, false));
                continue;
            }

            Long existingTrackId = existing != null ? existing.getTrackId() : null;
            JobTrackEntity existingTrack = existingTrackId != null ? trackById.get(existingTrackId) : null;

            // 兼容平滑升级：旧版曾把多条不匹配的平台期望暂挂在唯一默认轨道（如 ai）下，这里自动为其独立建轨并迁走已采岗位
            boolean isLegacyMismatchedDefault = existingTrack != null
                    && Integer.valueOf(1).equals(existingTrack.getIsDefault())
                    && !isTrackNameCompatibleWithExpectation(existingTrack, item);

            if (existingTrack != null && !isLegacyMismatchedDefault) {
                // 已在专属/匹配轨道上：严格保留用户本地绑定与名称，绝不覆盖
                resolvedImports.put(expectId, new ResolvedImport(existingTrack.getId(), null, false));
                continue;
            }

            // 1. 先按方向名查找是否已有同名轨道（支持跨平台同名合并，如 Boss + 智联都有「运维工程师」）
            JobTrackEntity matched = findTrackMatchingExpectationName(item, workingTracks);
            if (matched != null && matched.getId() != null) {
                if (jobTrackService != null && (existing == null || isLegacyMismatchedDefault)) {
                    try {
                        jobTrackService.ensureTrackBoundToPlatform(matched.getId(), platform);
                    } catch (Exception e) {
                        log.debug("自动挂载平台 {} 到已有方向 {} 失败（忽略）: {}", platform, matched.getName(), e.getMessage());
                    }
                }
                resolvedImports.put(expectId, new ResolvedImport(
                        matched.getId(),
                        isLegacyMismatchedDefault ? existingTrack.getId() : null,
                        false
                ));
                continue;
            }

            // 2. 尚无同名方向：自动导入为择栖可见可选的独立「求职方向（JobTrack）」
            if (jobTrackService != null) {
                try {
                    JobTrackModels.JobTrackDto createdTrack = createTrackAndPopulateProfile(
                            platform,
                            item.positionName(),
                            buildExpectLabel(item),
                            item.cityName(),
                            item.salaryMinK(),
                            item.salaryMaxK(),
                            workingTracks
                    );
                    if (createdTrack != null && createdTrack.getId() != null) {
                        JobTrackEntity synthetic = new JobTrackEntity();
                        synthetic.setId(createdTrack.getId());
                        synthetic.setName(createdTrack.getName());
                        synthetic.setProfileId(createdTrack.getProfileId());
                        synthetic.setEnabled(1);
                        synthetic.setIsDefault(0);
                        workingTracks.add(synthetic);
                        trackById.put(synthetic.getId(), synthetic);
                        autoImportedTracks++;
                        resolvedImports.put(expectId, new ResolvedImport(
                                createdTrack.getId(),
                                isLegacyMismatchedDefault ? existingTrack.getId() : null,
                                true
                        ));
                        continue;
                    }
                } catch (Exception e) {
                    log.warn("自动导入平台期望「{}」为求职方向失败（回退待绑）: {}", item.positionName(), e.getMessage());
                }
            }

            resolvedImports.put(expectId, new ResolvedImport(existingTrackId, null, false));
        }

        final int createdTrackCount = autoImportedTracks;
        boolean[] autoEnabledFlag = {false};
        Set<Long> tracksToRescore = ScoringWriteLock.executeInWriteTransaction(transactionManager, this::primeWriteLock, () -> {
            Set<Long> migratedTrackIds = new LinkedHashSet<>();
            autoEnabledFlag[0] = false;
            List<PlatformExpectationBindingEntity> existingRows = bindingMapper.selectList(
                    new QueryWrapper<PlatformExpectationBindingEntity>().eq("platform", platform)
            );
            Map<String, PlatformExpectationBindingEntity> existingByExpectId = new LinkedHashMap<>();
            if (existingRows != null) {
                for (PlatformExpectationBindingEntity row : existingRows) {
                    if (row.getExpectId() != null) {
                        existingByExpectId.put(row.getExpectId().trim(), row);
                    }
                }
            }

            Set<String> seenIds = new HashSet<>();
            for (DetectedExpectation item : detected) {
                String expectId = item.expectId().trim();
                seenIds.add(expectId);
                PlatformExpectationBindingEntity existing = existingByExpectId.get(expectId);
                ResolvedImport resolved = resolvedImports.get(expectId);
                if (existing != null) {
                    boolean canChangeBinding = !Integer.valueOf(1).equals(existing.getDismissed())
                            && !Integer.valueOf(1).equals(existing.getManualBound())
                            && new BindingSnapshot(existing).equals(bindingSnapshots.get(expectId));
                    existing.setExpectLabel(buildExpectLabel(item));
                    existing.setPositionName(trimNullable(item.positionName()));
                    existing.setPositionCode(trimNullable(item.positionCode()));
                    existing.setCityName(trimNullable(item.cityName()));
                    existing.setCityCode(trimNullable(item.cityCode()));
                    existing.setSalaryDesc(trimNullable(item.salaryDesc()));
                    existing.setSalaryMinK(item.salaryMinK());
                    existing.setSalaryMaxK(item.salaryMaxK());
                    existing.setRemovedOnPlatform(0);
                    existing.setLastDetectedAt(now);
                    existing.setUpdatedAt(now);
                    // 若刚完成了旧默认轨解绑迁移或自动补绑，写入目标轨道 ID；绝不覆盖用户手动停用或 dismissed
                    boolean changedBinding = canChangeBinding && resolved != null && resolved.targetTrackId() != null
                            && !resolved.targetTrackId().equals(existing.getTrackId());
                    if (changedBinding) {
                        existing.setTrackId(resolved.targetTrackId());
                    }
                    bindingMapper.updateById(existing);
                    if (changedBinding && resolved.migratedFromTrackId() != null
                            && ScoringModels.PLATFORM_BOSS.equals(platform) && bossService != null
                            && bossService.reassignExpectationJobsTrack(expectId, resolved.migratedFromTrackId(),
                                    resolved.targetTrackId()) > 0) {
                        migratedTrackIds.add(resolved.targetTrackId());
                    }
                } else {
                    PlatformExpectationBindingEntity created = new PlatformExpectationBindingEntity();
                    created.setPlatform(platform);
                    created.setExpectId(expectId);
                    created.setExpectLabel(buildExpectLabel(item));
                    created.setPositionName(trimNullable(item.positionName()));
                    created.setPositionCode(trimNullable(item.positionCode()));
                    created.setCityName(trimNullable(item.cityName()));
                    created.setCityCode(trimNullable(item.cityCode()));
                    created.setSalaryDesc(trimNullable(item.salaryDesc()));
                    created.setSalaryMinK(item.salaryMinK());
                    created.setSalaryMaxK(item.salaryMaxK());
                    created.setTrackId(resolved != null ? resolved.targetTrackId() : null);
                    created.setEnabled(1);
                    created.setRemovedOnPlatform(0);
                    created.setDismissed(0);
                    created.setLastDetectedAt(now);
                    created.setCreatedAt(now);
                    created.setUpdatedAt(now);
                    bindingMapper.insert(created);
                }
            }

            // 平台侧已移除的旧期望：只标 removed_on_platform=1 并自动停用采集，绝不删除本地轨道与历史数据
            for (PlatformExpectationBindingEntity row : existingByExpectId.values()) {
                if (!seenIds.contains(row.getExpectId().trim()) && !Integer.valueOf(1).equals(row.getRemovedOnPlatform())) {
                    bindingMapper.update(null, new UpdateWrapper<PlatformExpectationBindingEntity>()
                            .eq("id", row.getId()).set("removed_on_platform", 1));
                }
            }

            // 同步状态更新与“首次探测自动启用 enable_expect_feed”保护
            PlatformExpectationSyncStateEntity state = syncStateMapper.selectById(platform);
            boolean alreadyAutoEnabled = state != null && Integer.valueOf(1).equals(state.getAutoEnabledOnce());
            int nextAutoEnabledOnce = alreadyAutoEnabled ? 1 : 0;
            if (!detected.isEmpty() && !alreadyAutoEnabled) {
                enablePlatformExpectFeed(platform);
                nextAutoEnabledOnce = 1;
                autoEnabledFlag[0] = true;
            }

            String summaryMsg = buildSyncSummaryMessage(detected.size(), createdTrackCount, autoEnabledFlag[0], result.message());

            if (state == null) {
                state = new PlatformExpectationSyncStateEntity();
                state.setPlatform(platform);
                state.setLastSyncedAt(now);
                state.setLastStatus(status);
                state.setLastMessage(summaryMsg);
                state.setDetectedCount(detected.size());
                state.setAutoEnabledOnce(nextAutoEnabledOnce);
                state.setUpdatedAt(now);
                syncStateMapper.insert(state);
            } else {
                state.setLastSyncedAt(now);
                state.setLastStatus(status);
                state.setLastMessage(summaryMsg);
                state.setDetectedCount(detected.size());
                state.setAutoEnabledOnce(nextAutoEnabledOnce);
                state.setUpdatedAt(now);
                syncStateMapper.updateById(state);
            }
            return migratedTrackIds;
        });

        if (preScreenScoringService != null && jobTrackService != null) {
            for (Long tid : tracksToRescore) {
                try {
                    ScoringModels.PreferenceProfileDto profile = jobTrackService.getProfileForTrack(tid);
                    if (profile != null) {
                        preScreenScoringService.rescoreJobsConsistent(platform, profile, tid);
                    }
                } catch (Exception e) {
                    log.debug("迁移自选期望岗位后重算新方向 {} 预筛分失败（忽略）: {}", tid, e.getMessage());
                }
            }
        }

        String msg = buildSyncSummaryMessage(detected.size(), createdTrackCount, autoEnabledFlag[0], result.message());
        return new ReconcileOutcome(autoEnabledFlag[0], detected.size(), msg);
    }

    private static String buildSyncSummaryMessage(int detectedCount, int createdTracks, boolean autoEnabledNow, String fallbackMsg) {
        if (detectedCount <= 0) {
            return fallbackMsg != null && !fallbackMsg.isBlank() ? fallbackMsg : "当前账号暂未配置平台自选求职期望";
        }
        StringBuilder sb = new StringBuilder("已同步 ").append(detectedCount).append(" 条平台自选方向");
        if (createdTracks > 0) {
            sb.append("（已自动导入 ").append(createdTracks).append(" 个求职方向，顶部立即可选）");
        }
        if (autoEnabledNow) {
            sb.append("，并已自动启用「平台自选期望流」优先采集");
        }
        return sb.toString();
    }

    // ==================== 绑定更新与一键建轨 ====================

    public ExpectationBindingDto updateBinding(Long id, UpdateExpectationBindingRequest req) {
        if (id == null) throw new IllegalArgumentException("期望绑定 ID 不能为空");
        PlatformExpectationBindingEntity existing = bindingMapper.selectById(id);
        if (existing == null) throw new IllegalArgumentException("未找到对应的平台自选期望记录");
        if (req == null) return toDto(existing, loadTrackMap(), loadTracks());

        boolean removed = Integer.valueOf(1).equals(existing.getRemovedOnPlatform());
        UpdateWrapper<PlatformExpectationBindingEntity> uw = new UpdateWrapper<PlatformExpectationBindingEntity>()
                .eq("id", id)
                .set("updated_at", LocalDateTime.now());

        if (Boolean.TRUE.equals(req.clearTrack())) {
            uw.set("track_id", null).set("manual_bound", 1);
        } else if (req.trackId() != null) {
            if (jobTrackService != null && jobTrackService.getTrackEntityById(req.trackId()) == null) {
                throw new IllegalArgumentException("目标求职岗位轨道不存在");
            }
            uw.set("track_id", req.trackId()).set("manual_bound", 1);
            uw.set("dismissed", 0);
        }
        if (req.enabled() != null) {
            if (Boolean.TRUE.equals(req.enabled()) && removed) {
                throw new IllegalArgumentException("该期望已在招聘平台删除，无法重新启用采集");
            }
            uw.set("enabled", Boolean.TRUE.equals(req.enabled()) ? 1 : 0);
            if (Boolean.TRUE.equals(req.enabled())) {
                uw.set("dismissed", 0);
            }
        }
        bindingMapper.update(null, uw);
        PlatformExpectationBindingEntity refreshed = bindingMapper.selectById(id);
        // 启用或改绑期望时，确保目标轨道已挂载当前平台，避免采集时漏扫
        if (refreshed != null && refreshed.getTrackId() != null
                && Integer.valueOf(1).equals(refreshed.getEnabled())
                && jobTrackService != null) {
            try {
                jobTrackService.ensureTrackBoundToPlatform(refreshed.getTrackId(), refreshed.getPlatform());
            } catch (Exception ignored) {}
        }
        return toDto(refreshed, loadTrackMap(), loadTracks());
    }

    public record CreateTrackFromExpectationResult(
            JobTrackModels.JobTrackDto track,
            ExpectationBindingDto binding
    ) {}

    /**
     * 从单条平台自选期望一键创建（或恢复导入）择栖求职岗位轨道，并自动绑定。
     */
    public CreateTrackFromExpectationResult createTrackFromExpectation(Long bindingId) {
        if (bindingId == null) throw new IllegalArgumentException("期望绑定 ID 不能为空");
        if (jobTrackService == null) throw new IllegalStateException("求职岗位服务未就绪");
        PlatformExpectationBindingEntity binding = bindingMapper.selectById(bindingId);
        if (binding == null) throw new IllegalArgumentException("未找到对应的平台自选期望记录");

        JobTrackModels.JobTrackDto createdTrack = createTrackAndPopulateProfile(
                ScoringModels.normalizePlatform(binding.getPlatform()),
                binding.getPositionName(),
                binding.getExpectLabel(),
                binding.getCityName(),
                binding.getSalaryMinK(),
                binding.getSalaryMaxK(),
                loadTracks()
        );

        if (createdTrack != null && createdTrack.getId() != null) {
            boolean removed = Integer.valueOf(1).equals(binding.getRemovedOnPlatform());
            bindingMapper.update(null, new UpdateWrapper<PlatformExpectationBindingEntity>()
                    .eq("id", binding.getId())
                    .set("track_id", createdTrack.getId())
                    .set("manual_bound", 1)
                    .set("dismissed", 0)
                    .set(!removed, "enabled", 1)
                    .set("updated_at", LocalDateTime.now()));
        }

        PlatformExpectationBindingEntity refreshed = bindingMapper.selectById(binding.getId());
        return new CreateTrackFromExpectationResult(createdTrack, toDto(refreshed, loadTrackMap(), loadTracks()));
    }

    private JobTrackModels.JobTrackDto createTrackAndPopulateProfile(
            String platform,
            String positionName,
            String expectLabel,
            String cityName,
            Integer salaryMinK,
            Integer salaryMaxK,
            List<JobTrackEntity> existingTracks
    ) {
        String baseName = firstNonBlank(positionName, expectLabel, "平台自选方向");
        String trackName = buildUniqueTrackName(baseName, cityName, existingTracks);
        List<String> keywords = new ArrayList<>();
        if (positionName != null && !positionName.isBlank()) {
            keywords.add(positionName.trim());
        }

        JobTrackModels.CreateJobTrackRequest createReq = JobTrackModels.CreateJobTrackRequest.builder()
                .name(trackName)
                .enabled(true)
                .platforms(List.of(ScoringModels.normalizePlatform(platform)))
                .searchKeywords(keywords)
                .inheritBaseline(true)
                .applyResumeDraft(false)
                .autoGreet(false)
                .build();

        JobTrackModels.JobTrackDto createdTrack = jobTrackService.createTrack(createReq);

        // 仅在刚新建的轨道档案上写入期望城市与薪资，绝不影响任何已有轨道
        if (preferenceProfileService != null && createdTrack != null && createdTrack.getProfileId() != null) {
            try {
                ScoringModels.PreferenceProfileDto profile = preferenceProfileService.getProfileById(createdTrack.getProfileId());
                if (profile != null) {
                    boolean changed = false;
                    if (cityName != null && !cityName.isBlank()) {
                        profile.setHomeCity(cityName.trim());
                        changed = true;
                    }
                    if (salaryMinK != null && salaryMinK > 0) {
                        profile.setExpectedSalaryMinK(salaryMinK);
                        if (profile.getHardFloorSalaryK() == null || profile.getHardFloorSalaryK() > salaryMinK) {
                            profile.setHardFloorSalaryK(Math.max(1, (int) Math.floor(salaryMinK * 0.85)));
                        }
                        changed = true;
                    }
                    if (salaryMaxK != null && salaryMaxK > 0) {
                        int maxK = salaryMinK != null ? Math.max(salaryMinK, salaryMaxK) : salaryMaxK;
                        profile.setExpectedSalaryMaxK(maxK);
                        changed = true;
                    }
                    if (changed) {
                        preferenceProfileService.saveProfileById(createdTrack.getProfileId(), profile, false);
                        createdTrack = jobTrackService.getTrackDto(createdTrack.getId());
                    }
                }
            } catch (Exception e) {
                log.debug("回填新建方向城市/薪资失败（忽略）: {}", e.getMessage());
            }
        }
        return createdTrack;
    }

    // ==================== 收藏 / 感兴趣两阶段同步 ====================

    public FavoriteSyncResponse syncFavorites(String rawPlatform) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        PlatformFavoriteSyncer syncer = findFavoriteSyncer(platform);
        if (syncer == null) {
            return new FavoriteSyncResponse(false, platform, STATUS_UNSUPPORTED, "该平台暂未接入收藏同步", 0, 0, 0, 0, 0, 0);
        }
        AtomicBoolean guard = favSyncingByPlatform.computeIfAbsent(platform, k -> new AtomicBoolean(false));
        if (!guard.compareAndSet(false, true)) {
            return new FavoriteSyncResponse(false, platform, STATUS_ERROR, "正在同步收藏岗位，请稍候", 0, 0, 0, 0, 0, 0);
        }
        try {
            FavoriteListFetchResult fetched = syncer.fetchFavoriteList(platform);
            if (fetched == null) {
                return new FavoriteSyncResponse(false, platform, STATUS_ERROR, "未获取到收藏列表", 0, 0, 0, 0, 0, 0);
            }
            if (!STATUS_SUCCESS.equals(fetched.status())) {
                return new FavoriteSyncResponse(false, platform, fetched.status(),
                        firstNonBlank(fetched.message(), "同步收藏失败"), 0, 0, 0, 0, 0, 0);
            }
            if (ScoringModels.PLATFORM_BOSS.equals(platform)) {
                return reconcileBossFavorites(fetched.items(), fetched.confirmedApiOk(), fetched.truncated());
            }
            return new FavoriteSyncResponse(false, platform, STATUS_UNSUPPORTED, "该平台收藏落库将在 P2-B 接入", fetched.items().size(), 0, 0, 0, 0, 0);
        } catch (Exception e) {
            log.warn("同步平台 {} 收藏岗位异常: {}", platform, e.getMessage());
            return new FavoriteSyncResponse(false, platform, STATUS_ERROR, "同步收藏失败：" + (e.getMessage() != null ? e.getMessage() : "异常"), 0, 0, 0, 0, 0, 0);
        } finally {
            guard.set(false);
        }
    }

    /**
     * Boss 收藏两阶段同步（可独立单测）：
     * 阶段 1：列表层全量入库/打标 is_platform_favorite=1，已有完整 JD 老岗 0 点击且绝不改 updated_at；
     * 阶段 2：单次最多补抓 15 条缺 JD 的收藏岗，且严格受当日共享详情总桶约束；
     * 完成后触发本地 10 维规则初筛。
     */
    public FavoriteSyncResponse reconcileBossFavorites(List<PlatformFavoriteItem> rawItems) {
        return reconcileBossFavorites(rawItems, false, false);
    }

    private FavoriteSyncResponse reconcileBossFavorites(
            List<PlatformFavoriteItem> rawItems, boolean confirmedApiOk, boolean truncated
    ) {
        if (bossService == null) {
            return new FavoriteSyncResponse(false, ScoringModels.PLATFORM_BOSS, STATUS_ERROR, "Boss 数据服务未就绪", 0, 0, 0, 0, 0, 0);
        }
        List<PlatformFavoriteItem> items = rawItems != null ? rawItems : List.of();
        boolean canRemove = confirmedApiOk && !truncated && rawItems != null
                && items.stream().allMatch(item -> item != null && trimNullable(item.externalJobKey()) != null);
        List<BossJobDataEntity> storedJobs = bossService.listAllBossJobs();
        Map<String, BossJobDataEntity> byJobKey = new HashMap<>();
        Map<String, List<BossJobDataEntity>> byEncryptId = new HashMap<>();
        for (BossJobDataEntity row : storedJobs) {
            if (row == null) continue;
            String key = BossService.buildBossJobKey(row);
            if (!key.isBlank()) byJobKey.putIfAbsent(key, row);
            if (row.getEncryptId() != null && !row.getEncryptId().isBlank()) {
                byEncryptId.computeIfAbsent(row.getEncryptId().trim(), keyId -> new ArrayList<>()).add(row);
            }
        }

        long defaultTrackId = jobTrackService != null
                ? jobTrackService.resolveTrackIdOrDefault(null)
                : JobTrackModels.DEFAULT_TRACK_ID;
        String defaultTrackJson = "[" + defaultTrackId + "]";

        record BackfillCandidate(Long rowId, PlatformFavoriteItem item, String recruiterId) {}
        List<BackfillCandidate> missingJdQueue = new ArrayList<>();
        Set<Long> touchedRowIds = new LinkedHashSet<>();

        int newlyInserted = 0;
        Set<Long> matchedFavoriteRows = new HashSet<>();
        Set<String> ambiguousFavoriteIds = new HashSet<>();
        int existingMarked = 0;
        int closedSkipped = 0;

        for (PlatformFavoriteItem item : items) {
            if (item == null || item.externalJobKey() == null || item.externalJobKey().isBlank()) continue;
            String eid = item.externalJobKey().trim();
            String uid = trimNullable(item.encryptUserId());
            String exactKey = BossService.buildBossJobKey(eid, uid, null);
            List<BossJobDataEntity> sameJobId = byEncryptId.getOrDefault(eid, List.of());
            BossJobDataEntity existing;
            if (uid == null) {
                if (sameJobId.size() > 1) {
                    ambiguousFavoriteIds.add(eid);
                    continue;
                }
                existing = sameJobId.isEmpty() ? null : sameJobId.getFirst();
            } else {
                existing = byJobKey.get(exactKey);
                if (existing == null) {
                    List<BossJobDataEntity> legacyRows = sameJobId.stream()
                            .filter(row -> trimNullable(row.getEncryptUserId()) == null).limit(2).toList();
                    if (legacyRows.size() == 1 && !matchedFavoriteRows.contains(legacyRows.getFirst().getId())) {
                        existing = legacyRows.getFirst();
                    }
                }
            }

            if (existing != null && existing.getId() != null) {
                if (!matchedFavoriteRows.add(existing.getId())) continue;
                bossService.markBossJobFavorite(existing.getId(), true);
                existingMarked++;
                if (item.platformClosed()) {
                    bossService.markBossJobClosedWithoutTouchingUpdatedAt(existing.getId());
                    closedSkipped++;
                } else if (BossService.OBS_CLOSED_CONFIRMED.equalsIgnoreCase(existing.getObservationStatus())) {
                    closedSkipped++;
                } else if (existing.getJobDescription() == null || existing.getJobDescription().isBlank()) {
                    missingJdQueue.add(new BackfillCandidate(existing.getId(), item,
                            uid != null ? uid : trimNullable(existing.getEncryptUserId())));
                }
            } else {
                BossJobDataEntity entity = new BossJobDataEntity();
                entity.setEncryptId(eid);
                entity.setEncryptUserId(uid);
                entity.setJobName(firstNonBlank(item.jobName(), "Boss收藏岗位"));
                entity.setCompanyName(firstNonBlank(item.companyName(), "未知公司"));
                entity.setSalary(trimNullable(item.salary()));
                entity.setLocation(trimNullable(item.location()));
                entity.setExperience(trimNullable(item.experience()));
                entity.setDegree(trimNullable(item.degree()));
                entity.setIndustry(trimNullable(item.industry()));
                entity.setCompanyScale(trimNullable(item.companyScale()));
                entity.setFinancingStage(trimNullable(item.financingStage()));
                entity.setHrName(trimNullable(item.hrName()));
                entity.setHrPosition(trimNullable(item.hrPosition()));
                entity.setHrActiveStatus(trimNullable(item.hrActiveStatus()));
                entity.setJobLabels(trimNullable(item.jobLabels()));
                entity.setJobUrl(firstNonBlank(item.jobUrl(), "https://www.zhipin.com/job_detail/" + eid + ".html"));
                entity.setDeliveryStatus("未投递");
                if (item.platformClosed()) {
                    entity.setObservationStatus(BossService.OBS_CLOSED_CONFIRMED);
                    entity.setRecruitmentStatus("已关闭");
                    entity.setClosedAt(LocalDateTime.now());
                } else {
                    entity.setObservationStatus(BossService.OBS_ACTIVE);
                }
                entity.setIsBaseline(0);
                entity.setTrackIdsJson(defaultTrackJson);
                entity.setSourceType(CanonicalJob.SOURCE_PLATFORM_FAVORITE);
                entity.setIsPlatformFavorite(1);
                bossService.insertBossJob(entity);
                if (entity.getId() != null) {
                    byEncryptId.computeIfAbsent(eid, keyId -> new ArrayList<>()).add(entity);
                    matchedFavoriteRows.add(entity.getId());
                    byJobKey.put(BossService.buildBossJobKey(entity), entity);
                    newlyInserted++;
                    touchedRowIds.add(entity.getId());
                    if (item.platformClosed()) {
                        closedSkipped++;
                    } else {
                        missingJdQueue.add(new BackfillCandidate(entity.getId(), item, uid));
                    }
                }
            }
        }

        if (canRemove) {
            for (BossJobDataEntity row : storedJobs) {
                if (row != null && row.getId() != null
                        && Integer.valueOf(1).equals(row.getIsPlatformFavorite())
                        && !matchedFavoriteRows.contains(row.getId())
                        && !ambiguousFavoriteIds.contains(trimNullable(row.getEncryptId()))) {
                    bossService.markBossJobFavorite(row.getId(), false);
                }
            }
        }
        if (items.isEmpty() && !truncated) {
            return new FavoriteSyncResponse(true, ScoringModels.PLATFORM_BOSS, STATUS_SUCCESS,
                    canRemove ? "当前账号「感兴趣/收藏」列表为空" : "未能确认完整收藏列表",
                    0, 0, 0, 0, 0, 0);
        }

        // 阶段 2：受限补抓缺失 JD（单次最多 15 条 + 严格共用每日详情总桶）
        int detailsBackfilled = 0;
        int detailsClosedInStage2 = 0;
        boolean stoppedByBudget = false;
        boolean stoppedByAuthOrRisk = false;
        if (!missingJdQueue.isEmpty() && commFetcher != null) {
            BossConfigEntity bossCfg = bossService.getFirstConfig();
            int dailyLimit = CollectionLimitPolicy.clampDailyDetailLimit(
                    bossCfg != null ? bossCfg.getMonitorDailyDetailLimit() : null, false);
            LocalDate today = LocalDate.now();
            int cap = Math.min(FAVORITE_MAX_DETAIL_BACKFILL_PER_SYNC, missingJdQueue.size());
            for (int i = 0; i < cap; i++) {
                BackfillCandidate cand = missingJdQueue.get(i);
                if (!bossService.reserveDetailAttempt(today, dailyLimit)) {
                    stoppedByBudget = true;
                    break;
                }
                PlatformCommFetcher.FetchedJobDetail detail = commFetcher.fetchSingleJobDetail(
                        ScoringModels.PLATFORM_BOSS, cand.item().jobUrl(), cand.item().externalJobKey());
                if (detail == null) continue;
                if (PlatformCommFetcher.STATUS_NOT_LOGGED_IN.equals(detail.status())
                        || PlatformCommFetcher.STATUS_RISK_PAUSED.equals(detail.status())) {
                    stoppedByAuthOrRisk = true;
                    break;
                }
                String eid = cand.item().externalJobKey().trim();
                String detailJobId = trimNullable(detail.externalJobKey());
                String detailRecruiterId = trimNullable(detail.encryptUserId());
                boolean ambiguousId = byEncryptId.getOrDefault(eid, List.of()).size() > 1;
                if ((detailJobId != null && !eid.equals(detailJobId))
                        || (cand.recruiterId() != null && detailRecruiterId != null
                            && !cand.recruiterId().equals(detailRecruiterId))
                        || (ambiguousId && (cand.recruiterId() == null || detailRecruiterId == null))) continue;
                if (PlatformCommFetcher.STATUS_CLOSED.equals(detail.status())) {
                    bossService.markBossJobClosedWithoutTouchingUpdatedAt(cand.rowId());
                    detailsClosedInStage2++;
                    closedSkipped++;
                    continue;
                }
                if (PlatformCommFetcher.STATUS_SUCCESS.equals(detail.status())) {
                    bossService.fillMissingFavoriteJobDetail(cand.rowId(), detail);
                    detailsBackfilled++;
                    touchedRowIds.add(cand.rowId());
                }
            }
        }

        // 触发本地 10 维规则初筛（0 AI 消耗）
        int scoredCount = 0;
        if (!touchedRowIds.isEmpty() && preScreenScoringService != null && preferenceProfileService != null) {
            try {
                ScoringModels.PreferenceProfileDto activeProfile = preferenceProfileService.getOrCreateActiveProfile();
                for (Long rowId : touchedRowIds) {
                    scoredCount += preScreenScoringService.rescoreJob(ScoringModels.PLATFORM_BOSS, rowId, activeProfile);
                }
            } catch (Exception e) {
                log.debug("收藏同步后触发本地规则初筛失败（忽略）: {}", e.getMessage());
            }
        }

        int remainingMissing = Math.max(0, missingJdQueue.size() - detailsBackfilled - detailsClosedInStage2);
        StringBuilder msg = new StringBuilder();
        if (truncated) {
            msg.append("已同步最近 ").append(items.size()).append(" 条收藏，平台仍有更多收藏未继续翻页");
        } else {
            msg.append("已同步 ").append(items.size()).append(" 条平台收藏");
        }
        msg.append("（新入库 ").append(newlyInserted).append(" 条，老岗打标 ").append(existingMarked)
                .append(" 条，补抓 JD ").append(detailsBackfilled).append(" 条");
        if (closedSkipped > 0) {
            msg.append("，其中 ").append(closedSkipped).append(" 条原岗已停招/关闭已跳过补抓");
        }
        msg.append("）");
        if (stoppedByAuthOrRisk) {
            msg.append("；补抓途中遇到登录失效或安全验证已提前停止");
        } else if (stoppedByBudget) {
            msg.append("；今日详情总配额已满，其余 ").append(remainingMissing).append(" 条待明日或点开按需补抓");
        } else if (missingJdQueue.size() > FAVORITE_MAX_DETAIL_BACKFILL_PER_SYNC && remainingMissing > 0) {
            msg.append("；为保护账号单次最多补抓 ").append(FAVORITE_MAX_DETAIL_BACKFILL_PER_SYNC)
                    .append(" 条，其余 ").append(remainingMissing).append(" 条已入库列表，下次可续补或点开按需补抓");
        } else if (remainingMissing > 0) {
            msg.append("；其余 ").append(remainingMissing).append(" 条暂未读到完整 JD，可在详情抽屉点「按需补抓原岗 JD」");
        }

        return new FavoriteSyncResponse(
                true,
                ScoringModels.PLATFORM_BOSS,
                STATUS_SUCCESS,
                msg.toString(),
                items.size(),
                newlyInserted,
                existingMarked,
                detailsBackfilled,
                remainingMissing,
                scoredCount
        );
    }

    // ==================== 内部辅助 ====================

    private ExpectationOverviewResponse buildOverview(String platform, boolean autoEnabledNow, String overrideMsg) {
        List<PlatformExpectationBindingEntity> rows = bindingMapper.selectList(
                new QueryWrapper<PlatformExpectationBindingEntity>()
                        .eq("platform", platform)
                        .orderByAsc("removed_on_platform")
                        .orderByDesc("enabled")
                        .orderByAsc("id")
        );
        List<JobTrackEntity> tracks = loadTracks();
        Map<Long, JobTrackEntity> trackMap = toTrackMap(tracks);
        List<ExpectationBindingDto> dtos = new ArrayList<>();
        if (rows != null) {
            for (PlatformExpectationBindingEntity row : rows) {
                dtos.add(toDto(row, trackMap, tracks));
            }
        }
        PlatformExpectationSyncStateEntity state = syncStateMapper.selectById(platform);
        ExpectationSyncStateDto stateDto = state == null ? null : new ExpectationSyncStateDto(
                state.getPlatform(),
                state.getLastSyncedAt() != null ? state.getLastSyncedAt().format(DT_FMT) : null,
                state.getLastStatus(),
                state.getLastMessage(),
                state.getDetectedCount() != null ? state.getDetectedCount() : 0,
                Integer.valueOf(1).equals(state.getAutoEnabledOnce())
        );

        boolean[] flags = readPlatformSourceFlags(platform);
        String msg = overrideMsg != null ? overrideMsg : (stateDto != null ? stateDto.lastMessage() : null);
        return new ExpectationOverviewResponse(
                platform,
                supportsExpectationDetection(platform),
                flags[0],
                flags[1],
                autoEnabledNow,
                stateDto,
                dtos,
                msg
        );
    }

    private ExpectationBindingDto toDto(
            PlatformExpectationBindingEntity row,
            Map<Long, JobTrackEntity> trackMap,
            List<JobTrackEntity> allTracks
    ) {
        JobTrackEntity bound = row.getTrackId() != null ? trackMap.get(row.getTrackId()) : null;
        JobTrackEntity suggested = bound == null ? suggestTrack(row, allTracks) : null;
        return new ExpectationBindingDto(
                row.getId(),
                row.getPlatform(),
                row.getExpectId(),
                row.getExpectLabel(),
                row.getPositionName(),
                row.getPositionCode(),
                row.getCityName(),
                row.getCityCode(),
                row.getSalaryDesc(),
                row.getSalaryMinK(),
                row.getSalaryMaxK(),
                bound != null ? bound.getId() : null,
                bound != null ? bound.getName() : null,
                suggested != null ? suggested.getId() : null,
                suggested != null ? suggested.getName() : null,
                Integer.valueOf(1).equals(row.getEnabled()) && !Integer.valueOf(1).equals(row.getRemovedOnPlatform()),
                Integer.valueOf(1).equals(row.getRemovedOnPlatform()),
                Integer.valueOf(1).equals(row.getDismissed()),
                row.getLastDetectedAt() != null ? row.getLastDetectedAt().format(DT_FMT) : null
        );
    }

    /**
     * 按方向名称精确查找已有轨道（支持跨平台同名合并，如 Boss 与智联均有「运维工程师」时归入同一轨道）。
     * 仅比对轨道名本身，绝不因某轨道搜索词包含泛词而误把全新自选方向塞入旧轨道。
     */
    private JobTrackEntity findTrackMatchingExpectationName(DetectedExpectation item, List<JobTrackEntity> tracks) {
        if (item == null || tracks == null || tracks.isEmpty()) return null;
        for (JobTrackEntity track : tracks) {
            if (isTrackNameCompatibleWithExpectation(track, item)) {
                return track;
            }
        }
        return null;
    }

    private static boolean isTrackNameCompatibleWithExpectation(JobTrackEntity track, DetectedExpectation item) {
        if (track == null || item == null) return false;
        String trackName = normalizeMatchText(track.getName());
        String pos = normalizeMatchText(firstNonBlank(item.positionName(), item.expectLabel()));
        if (trackName.isEmpty() || pos.isEmpty()) return false;
        if (trackName.equals(pos)) return true;
        String city = normalizeMatchText(item.cityName() != null ? item.cityName().replace("市", "") : null);
        if (!city.isEmpty() && trackName.equals(pos + city)) {
            return true;
        }
        return false;
    }

    private JobTrackEntity suggestTrack(PlatformExpectationBindingEntity binding, List<JobTrackEntity> tracks) {
        if (binding == null || tracks == null || tracks.isEmpty()) return null;
        String pos = normalizeMatchText(firstNonBlank(binding.getPositionName(), binding.getExpectLabel()));
        if (pos.isEmpty()) return null;
        JobTrackEntity best = null;
        int bestScore = 0;
        for (JobTrackEntity track : tracks) {
            int score = computeTrackMatchScore(pos, binding.getCityName(), track);
            if (score > bestScore) {
                bestScore = score;
                best = track;
            }
        }
        return bestScore >= 2 ? best : null;
    }

    private int computeTrackMatchScore(String normalizedPos, String cityName, JobTrackEntity track) {
        int score = 0;
        String trackName = normalizeMatchText(track.getName());
        if (!trackName.isEmpty()) {
            if (trackName.equals(normalizedPos)) score += 6;
            else if (trackName.contains(normalizedPos) || normalizedPos.contains(trackName)) score += 4;
            else if (hasTokenOverlap(normalizedPos, trackName)) score += 2;
        }
        for (String kw : JobTrackService.parseStringList(track.getSearchKeywordsJson())) {
            String nk = normalizeMatchText(kw);
            if (nk.isEmpty()) continue;
            if (nk.equals(normalizedPos)) {
                score += 5;
                break;
            }
            if (nk.contains(normalizedPos) || normalizedPos.contains(nk)) {
                score += 3;
                break;
            }
        }
        if (score > 0 && cityName != null && !cityName.isBlank() && preferenceProfileService != null && track.getProfileId() != null) {
            try {
                var prof = preferenceProfileService.getProfileById(track.getProfileId());
                if (prof != null && prof.getHomeCity() != null && !prof.getHomeCity().isBlank()) {
                    String c1 = cityName.replace("市", "").trim();
                    String c2 = prof.getHomeCity().replace("市", "").trim();
                    if (c1.equals(c2)) score += 1;
                }
            } catch (Exception ignored) {}
        }
        return score;
    }

    private static boolean hasTokenOverlap(String a, String b) {
        if (a.length() < 2 || b.length() < 2) return false;
        int hits = 0;
        for (int i = 0; i <= a.length() - 2; i++) {
            String bigram = a.substring(i, i + 2);
            if (b.contains(bigram)) hits++;
        }
        return hits >= 2;
    }

    private static String normalizeMatchText(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s·•・/\\\\|()（）\\-_]+", "");
    }

    private String buildUniqueTrackName(String baseName, String cityName, List<JobTrackEntity> tracks) {
        Set<String> existingNames = new HashSet<>();
        List<JobTrackEntity> source = tracks != null ? tracks : loadTracks();
        for (JobTrackEntity t : source) {
            if (t.getName() != null) existingNames.add(t.getName().trim().toLowerCase(Locale.ROOT));
        }
        String candidate = baseName.trim();
        if (candidate.length() > 28) candidate = candidate.substring(0, 28);
        if (!existingNames.contains(candidate.toLowerCase(Locale.ROOT))) {
            return candidate;
        }
        if (cityName != null && !cityName.isBlank()) {
            String withCity = candidate + "·" + cityName.replace("市", "").trim();
            if (withCity.length() > 32) withCity = withCity.substring(0, 32);
            if (!existingNames.contains(withCity.toLowerCase(Locale.ROOT))) {
                return withCity;
            }
        }
        for (int i = 2; i <= 9; i++) {
            String numbered = candidate + " " + i;
            if (!existingNames.contains(numbered.toLowerCase(Locale.ROOT))) {
                return numbered;
            }
        }
        return candidate;
    }

    private boolean[] readPlatformSourceFlags(String platform) {
        boolean expectFeed = false;
        boolean keywordSearch = true;
        switch (platform) {
            case ScoringModels.PLATFORM_BOSS -> {
                BossConfigEntity cfg = bossService != null ? bossService.getFirstConfig() : null;
                if (cfg != null) {
                    expectFeed = Integer.valueOf(1).equals(cfg.getEnableExpectFeed());
                    keywordSearch = !Integer.valueOf(0).equals(cfg.getEnableKeywordSearch());
                }
            }
            case ScoringModels.PLATFORM_ZHILIAN -> {
                ZhilianConfigEntity cfg = zhilianService != null ? zhilianService.getFirstConfig() : null;
                if (cfg != null) {
                    expectFeed = Integer.valueOf(1).equals(cfg.getEnableExpectFeed());
                    keywordSearch = !Integer.valueOf(0).equals(cfg.getEnableKeywordSearch());
                }
            }
            case ScoringModels.PLATFORM_LIEPIN -> {
                LiepinConfigEntity cfg = liepinService != null ? liepinService.getFirstConfig() : null;
                if (cfg != null) {
                    expectFeed = Integer.valueOf(1).equals(cfg.getEnableExpectFeed());
                    keywordSearch = !Integer.valueOf(0).equals(cfg.getEnableKeywordSearch());
                }
            }
            case ScoringModels.PLATFORM_JOB51 -> {
                Job51ConfigEntity cfg = job51Service != null ? job51Service.getFirstConfig() : null;
                if (cfg != null) {
                    expectFeed = Integer.valueOf(1).equals(cfg.getEnableExpectFeed());
                    keywordSearch = !Integer.valueOf(0).equals(cfg.getEnableKeywordSearch());
                }
            }
            default -> {}
        }
        return new boolean[]{expectFeed, keywordSearch};
    }

    private void enablePlatformExpectFeed(String platform) {
        try {
            switch (platform) {
                case ScoringModels.PLATFORM_BOSS -> {
                    if (bossService != null) {
                        BossConfigEntity patch = new BossConfigEntity();
                        patch.setEnableExpectFeed(1);
                        bossService.saveOrUpdateFirstSelective(patch);
                    }
                }
                case ScoringModels.PLATFORM_ZHILIAN -> {
                    if (zhilianService != null) {
                        ZhilianConfigEntity patch = new ZhilianConfigEntity();
                        patch.setEnableExpectFeed(1);
                        zhilianService.saveOrUpdateFirstSelective(patch);
                    }
                }
                case ScoringModels.PLATFORM_LIEPIN -> {
                    if (liepinService != null) {
                        LiepinConfigEntity patch = new LiepinConfigEntity();
                        patch.setEnableExpectFeed(1);
                        liepinService.saveOrUpdateFirstSelective(patch);
                    }
                }
                case ScoringModels.PLATFORM_JOB51 -> {
                    if (job51Service != null) {
                        Job51ConfigEntity patch = new Job51ConfigEntity();
                        patch.setEnableExpectFeed(1);
                        job51Service.saveOrUpdateFirstSelective(patch);
                    }
                }
                default -> {}
            }
        } catch (Exception e) {
            log.warn("自动启用 {} 平台自选期望流失败（忽略）: {}", platform, e.getMessage());
        }
    }

    private void recordSyncFailure(String platform, String status, String message) {
        try {
            LocalDateTime now = LocalDateTime.now();
            PlatformExpectationSyncStateEntity state = syncStateMapper.selectById(platform);
            if (state == null) {
                state = new PlatformExpectationSyncStateEntity();
                state.setPlatform(platform);
                state.setLastStatus(status);
                state.setLastMessage(message);
                state.setDetectedCount(0);
                state.setAutoEnabledOnce(0);
                state.setUpdatedAt(now);
                syncStateMapper.insert(state);
            } else {
                state.setLastStatus(status);
                state.setLastMessage(message);
                state.setUpdatedAt(now);
                syncStateMapper.updateById(state);
            }
        } catch (Exception ignored) {}
    }

    private void primeWriteLock() {
        syncStateMapper.update(null, new UpdateWrapper<PlatformExpectationSyncStateEntity>()
                .eq("platform", "__lock_probe__")
                .set("updated_at", LocalDateTime.now()));
    }

    private PlatformExpectationProvider findExpectationProvider(String platform) {
        if (expectationProviders == null) return null;
        for (PlatformExpectationProvider p : expectationProviders) {
            if (p != null && p.supportsExpectationDetection(platform)) {
                return p;
            }
        }
        return null;
    }

    private PlatformFavoriteSyncer findFavoriteSyncer(String platform) {
        if (favoriteSyncers == null) return null;
        for (PlatformFavoriteSyncer s : favoriteSyncers) {
            if (s != null && s.supportsFavoriteSync(platform)) {
                return s;
            }
        }
        return null;
    }

    private List<JobTrackEntity> loadTracks() {
        return jobTrackService != null ? jobTrackService.listTrackEntities() : List.of();
    }

    private Map<Long, JobTrackEntity> loadTrackMap() {
        return toTrackMap(loadTracks());
    }

    private static Map<Long, JobTrackEntity> toTrackMap(List<JobTrackEntity> tracks) {
        Map<Long, JobTrackEntity> map = new LinkedHashMap<>();
        if (tracks != null) {
            for (JobTrackEntity t : tracks) {
                if (t.getId() != null) map.put(t.getId(), t);
            }
        }
        return map;
    }

    private static List<DetectedExpectation> dedupeDetected(List<DetectedExpectation> items) {
        if (items == null || items.isEmpty()) return List.of();
        Map<String, DetectedExpectation> map = new LinkedHashMap<>();
        for (DetectedExpectation item : items) {
            if (item == null || item.expectId() == null || item.expectId().isBlank()) continue;
            map.putIfAbsent(item.expectId().trim(), item);
        }
        return new ArrayList<>(map.values());
    }

    private static String buildExpectLabel(DetectedExpectation item) {
        if (item.expectLabel() != null && !item.expectLabel().isBlank()) {
            return item.expectLabel().trim();
        }
        String pos = trimNullable(item.positionName());
        String city = trimNullable(item.cityName());
        if (pos != null && city != null) return pos + " · " + city;
        if (pos != null) return pos;
        return "自选期望 #" + item.expectId();
    }

    private static String trimNullable(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return "";
    }
}
