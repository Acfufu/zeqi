package com.zeqi.application.scoring.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.entity.BossOptionEntity;
import com.zeqi.application.entity.Job51OptionEntity;
import com.zeqi.application.scoring.dto.JobTrackModels;
import com.zeqi.application.scoring.dto.JobTrackModels.*;
import com.zeqi.application.scoring.dto.ResumeModels.ParsedResumeDraftDto;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.dto.ScoringModels.HardVetoRules;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.entity.JobAnalysisTaskEntity;
import com.zeqi.application.scoring.entity.JobEvaluationEntity;
import com.zeqi.application.scoring.entity.JobEvaluationHistoryEntity;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.entity.UserResumeEntity;
import com.zeqi.application.scoring.mapper.JobAnalysisTaskMapper;
import com.zeqi.application.scoring.mapper.JobEvaluationHistoryMapper;
import com.zeqi.application.scoring.mapper.JobEvaluationMapper;
import com.zeqi.application.scoring.mapper.JobTrackMapper;
import com.zeqi.application.scoring.mapper.UserResumeMapper;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.Job51Service;
import com.zeqi.application.service.LiepinService;
import com.zeqi.application.service.ZhilianService;
import com.zeqi.worker.boss.BossConfig;
import com.zeqi.worker.job51.Job51Config;
import com.zeqi.worker.liepin.LiepinConfig;
import com.zeqi.worker.zhilian.ZhilianConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 「求职岗位（Job Track）」中枢服务：
 * 1. 管理多方向求职岗位 CRUD、默认主岗切换、复制派生与共享个人基线同步；
 * 2. 统一维护 track_ids_json 合并与归属判定；
 * 3. 提供同平台单账号串行 Weighted Round-Robin 轨道调度顺序与公平风控额度切分；
 * 4. 在采集运行时按求职岗位动态覆写各平台搜索参数副本（绝不污染账号级平台设置）。
 */
@Slf4j
@Service
@DependsOn("scoringSchemaInitializer")
@RequiredArgsConstructor
public class JobTrackService {

    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\\r\\n\\t]]");

    private final JobTrackMapper jobTrackMapper;
    private final PreferenceProfileService preferenceProfileService;

    @Autowired(required = false)
    private UserResumeMapper userResumeMapper;

    @Autowired(required = false)
    private UserResumeService userResumeService;

    @Autowired(required = false)
    private JobEvaluationMapper evaluationMapper;

    @Autowired(required = false)
    private JobAnalysisTaskMapper analysisTaskMapper;

    @Autowired(required = false)
    private PlatformJobAdapterRegistry adapterRegistry;

    @Autowired(required = false)
    private BossService bossService;

    @Autowired(required = false)
    private LiepinService liepinService;

    @Autowired(required = false)
    private ZhilianService zhilianService;

    @Autowired(required = false)
    private Job51Service job51Service;

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private JobEvaluationHistoryMapper evaluationHistoryMapper;

    @Autowired(required = false)
    private com.zeqi.application.scoring.mapper.PlatformExpectationBindingMapper expectationBindingMapper;

    public void setPlatformServicesForTesting(
            BossService bossService,
            LiepinService liepinService,
            ZhilianService zhilianService,
            Job51Service job51Service
    ) {
        this.bossService = bossService;
        this.liepinService = liepinService;
        this.zhilianService = zhilianService;
        this.job51Service = job51Service;
    }

    private void primeTrackWriteLock() {
        jobTrackMapper.update(null, new UpdateWrapper<JobTrackEntity>().setSql("id = id").apply("1 = 0"));
    }

    /**
     * 确保至少存在 1 条默认求职岗位记录（兼容全新空库首次启动或单测环境）。
     */
    public JobTrackEntity ensureDefaultTrackExists() {
        List<JobTrackEntity> existing = listTrackEntitiesRaw();
        if (!existing.isEmpty()) {
            return pickDefaultEntity(existing);
        }
        return ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    List<JobTrackEntity> again = listTrackEntitiesRaw();
                    if (!again.isEmpty()) {
                        return pickDefaultEntity(again);
                    }
                    PreferenceProfileDto activeProfile = preferenceProfileService.getOrCreateActiveProfile();
                    String name = (activeProfile.getTargetRoles() != null && !activeProfile.getTargetRoles().isEmpty())
                            ? trimLen(activeProfile.getTargetRoles().get(0), 24)
                            : "默认求职岗位";
                    LocalDateTime now = LocalDateTime.now();
                    JobTrackEntity track = new JobTrackEntity();
                    track.setName(name.isBlank() ? "默认求职岗位" : name);
                    track.setColorTag("celadon");
                    track.setEnabled(1);
                    track.setIsDefault(1);
                    track.setPriority(100);
                    track.setQuotaWeight(1);
                    track.setResumeId(activeProfile.getActiveResumeId());
                    track.setProfileId(activeProfile.getId());
                    track.setPlatformsJson(toJsonArray(JobTrackModels.ALL_PLATFORMS));
                    track.setSearchKeywordsJson(toJsonArray(activeProfile.getTargetRoles()));
                    track.setSayHiOverride(null);
                    track.setAutoGreet(0);
                    track.setCreatedAt(now);
                    track.setUpdatedAt(now);
                    jobTrackMapper.insert(track);
                    log.info("已自动引导默认求职岗位 Track #{}「{}」(profileId={})", track.getId(), track.getName(), track.getProfileId());
                    return track;
                }
        );
    }

    public List<JobTrackEntity> listTrackEntities() {
        ensureDefaultTrackExists();
        return listTrackEntitiesRaw();
    }

    private List<JobTrackEntity> listTrackEntitiesRaw() {
        List<JobTrackEntity> rows = jobTrackMapper.selectList(
                new QueryWrapper<JobTrackEntity>().orderByDesc("is_default").orderByAsc("priority", "id")
        );
        return rows != null ? rows : Collections.emptyList();
    }

    private static JobTrackEntity pickDefaultEntity(List<JobTrackEntity> tracks) {
        for (JobTrackEntity t : tracks) {
            if (Integer.valueOf(1).equals(t.getIsDefault())) return t;
        }
        return tracks.get(0);
    }

    public JobTrackEntity getDefaultTrackEntity() {
        return ensureDefaultTrackExists();
    }

    public long resolveTrackIdOrDefault(Long requestedTrackId) {
        if (requestedTrackId != null && requestedTrackId > 0) {
            JobTrackEntity found = jobTrackMapper.selectById(requestedTrackId);
            if (found != null) return found.getId();
        }
        JobTrackEntity def = ensureDefaultTrackExists();
        return def != null && def.getId() != null ? def.getId() : JobTrackModels.DEFAULT_TRACK_ID;
    }

    public JobTrackEntity getTrackEntityById(Long trackId) {
        if (trackId == null || trackId <= 0) return null;
        return jobTrackMapper.selectById(trackId);
    }

    public JobTrackEntity requireTrackEntity(Long trackId) {
        JobTrackEntity entity = getTrackEntityById(trackId);
        if (entity == null) {
            throw new NoSuchElementException("未找到对应的求职岗位 (id=" + trackId + ")");
        }
        return entity;
    }

    /**
     * 按 trackId 读取该求职岗位专属的偏好与权重档案；若 trackId 为空则自动返回默认主岗档案。
     */
    public PreferenceProfileDto getProfileForTrack(Long trackId) {
        JobTrackEntity track = (trackId != null && trackId > 0)
                ? getTrackEntityById(trackId)
                : ensureDefaultTrackExists();
        if (track != null && track.getProfileId() != null) {
            PreferenceProfileDto dto = preferenceProfileService.getProfileById(track.getProfileId());
            if (dto != null) return dto;
        }
        return preferenceProfileService.getOrCreateActiveProfile();
    }

    /**
     * 列出全部求职岗位（附简历标题/配图态、岗位数与 S/A 计数，可选按平台过滤计数）。
     */
    public List<JobTrackDto> listTracks(String platformFilter) {
        List<JobTrackEntity> entities = listTrackEntities();
        String normPlat = (platformFilter != null && !platformFilter.isBlank() && !"all".equalsIgnoreCase(platformFilter.trim()))
                ? ScoringModels.normalizePlatform(platformFilter) : null;

        Map<Long, UserResumeEntity> resumeMap = new HashMap<>();
        if (userResumeMapper != null) {
            List<UserResumeEntity> allResumes = userResumeMapper.selectList(null);
            if (allResumes != null) {
                for (UserResumeEntity r : allResumes) {
                    if (r.getId() != null) resumeMap.put(r.getId(), r);
                }
            }
        }

        // 统计每个轨道命中的有效在招岗位数与 S/A 计数
        Map<Long, Long> matchedCounts = new HashMap<>();
        Map<Long, Long> sCounts = new HashMap<>();
        Map<Long, Long> aCounts = new HashMap<>();
        long defaultTrackId = pickDefaultEntity(entities).getId();

        List<String> platformsToScan = normPlat != null ? List.of(normPlat) : JobTrackModels.ALL_PLATFORMS;
        Map<Long, Set<String>> trackMatchedKeys = new HashMap<>();
        Map<Long, List<String>> keywordsByTrack = new HashMap<>();
        for (JobTrackEntity t : entities) {
            trackMatchedKeys.put(t.getId(), new HashSet<>());
            keywordsByTrack.put(t.getId(), resolveTrackKeywords(t, preferenceProfileService.getProfileById(t.getProfileId())));
        }

        for (String plat : platformsToScan) {
            List<BossJobDataEntity> jobs = loadPlatformJobsQuietly(plat);
            for (BossJobDataEntity job : jobs) {
                if (Integer.valueOf(1).equals(job.getUserIgnored())
                        || Integer.valueOf(1).equals(job.getUserArchived())
                        || BossService.isPlatformClosed(job)) {
                    continue;
                }
                String key = BossService.buildBossJobKey(job);
                if (key.isBlank()) continue;
                for (var entry : trackMatchedKeys.entrySet()) {
                    if (jobBelongsToTrack(job, entry.getKey(), defaultTrackId, keywordsByTrack.get(entry.getKey()))) {
                        entry.getValue().add(plat + ":" + key);
                    }
                }
            }
        }
        for (Map.Entry<Long, Set<String>> entry : trackMatchedKeys.entrySet()) {
            matchedCounts.put(entry.getKey(), (long) entry.getValue().size());
        }

        if (evaluationMapper != null) {
            QueryWrapper<JobEvaluationEntity> qw = new QueryWrapper<JobEvaluationEntity>()
                    .eq("eval_stage", ScoringModels.STAGE_PRE_SCREEN)
                    .in("grade", List.of("S", "A"));
            if (normPlat != null) {
                qw.eq("platform", normPlat);
            }
            List<JobEvaluationEntity> evals = evaluationMapper.selectList(qw);
            if (evals != null) {
                for (JobEvaluationEntity e : evals) {
                    long tid = e.getTrackId() != null && e.getTrackId() > 0 ? e.getTrackId() : defaultTrackId;
                    Set<String> owned = trackMatchedKeys.get(tid);
                    String composite = ScoringModels.normalizePlatform(e.getPlatform()) + ":" + e.getJobKey();
                    if (owned == null || !owned.contains(composite)) {
                        continue;
                    }
                    if ("S".equals(e.getGrade())) {
                        sCounts.merge(tid, 1L, Long::sum);
                    } else if ("A".equals(e.getGrade())) {
                        aCounts.merge(tid, 1L, Long::sum);
                    }
                }
            }
        }

        List<JobTrackDto> out = new ArrayList<>(entities.size());
        for (JobTrackEntity e : entities) {
            out.add(toDto(e, resumeMap.get(e.getResumeId()),
                    matchedCounts.getOrDefault(e.getId(), 0L),
                    sCounts.getOrDefault(e.getId(), 0L),
                    aCounts.getOrDefault(e.getId(), 0L)));
        }
        return out;
    }

    public JobTrackDto getTrackDto(Long trackId) {
        JobTrackEntity entity = requireTrackEntity(trackId);
        List<JobTrackDto> all = listTracks(null);
        for (JobTrackDto dto : all) {
            if (Objects.equals(dto.getId(), entity.getId())) {
                return dto;
            }
        }
        UserResumeEntity resume = (entity.getResumeId() != null && userResumeMapper != null)
                ? userResumeMapper.selectById(entity.getResumeId()) : null;
        return toDto(entity, resume, 0L, 0L, 0L);
    }

    /**
     * 新建「求职岗位（Job Track）」：支持 30 秒建轨（自动继承个人基线、可选套用母版识别结果或行业/应届预设、或克隆已有岗位）。
     */
    public JobTrackDto createTrack(CreateJobTrackRequest req) {
        if (req == null) throw new IllegalArgumentException("创建求职岗位参数不能为空");
        String cleanName = sanitizeName(req.getName());
        if (cleanName.isBlank()) {
            throw new IllegalArgumentException("请填写求职岗位名称（例如：电商运营主管、AI 产品经理）");
        }

        JobTrackEntity defaultTrack = ensureDefaultTrackExists();
        PreferenceProfileDto baseline = getProfileForTrack(defaultTrack.getId());

        // 1. 组装初始偏好档案
        PreferenceProfileDto seed;
        if (req.getCloneFromTrackId() != null && req.getCloneFromTrackId() > 0) {
            seed = copyProfile(getProfileForTrack(req.getCloneFromTrackId()));
        } else {
            seed = PreferenceProfileDto.builder()
                    .presetMode("BALANCED")
                    .targetRoles(new ArrayList<>())
                    .targetLevel("MID")
                    .targetLevels(new ArrayList<>(List.of("MID")))
                    .coreSkills(new ArrayList<>())
                    .bonusSkills(new ArrayList<>())
                    .resumeText("")
                    .expectedSalaryMinK(10)
                    .expectedSalaryMaxK(20)
                    .hardFloorSalaryK(8)
                    .homeCity("")
                    .preferredDistricts(new ArrayList<>())
                    .remotePreference("ANY")
                    .dimensionStars(new LinkedHashMap<>(ScoringModels.defaultPresets().get(0).getStars()))
                    .weights(new LinkedHashMap<>(ScoringModels.defaultPresets().get(0).getWeights()))
                    .hardVetoRules(new HardVetoRules())
                    .unseenWarnDays(7)
                    .unseenDemoteDays(14)
                    .syncWithBossConfig(false)
                    .jobType("全职")
                    .filterDeadHr(true)
                    .userDegree("")
                    .excludeKeywords(new ArrayList<>())
                    .build();

            if (req.isInheritBaseline() && baseline != null) {
                seed.setUserDegree(baseline.getUserDegree());
                seed.setHomeCity(baseline.getHomeCity());
                seed.setRemotePreference(baseline.getRemotePreference());
                seed.setPreferredDistricts(baseline.getPreferredDistricts() != null
                        ? new ArrayList<>(baseline.getPreferredDistricts()) : new ArrayList<>());
                if (baseline.getHardVetoRules() != null) {
                    seed.setHardVetoRules(HardVetoRules.builder()
                            .vetoBlacklist(baseline.getHardVetoRules().isVetoBlacklist())
                            .vetoOutsource(baseline.getHardVetoRules().isVetoOutsource())
                            .vetoHeadhunter(baseline.getHardVetoRules().isVetoHeadhunter())
                            .vetoBelowFloorSalary(baseline.getHardVetoRules().isVetoBelowFloorSalary())
                            .vetoSingleRest(baseline.getHardVetoRules().isVetoSingleRest())
                            .build());
                }
                seed.setExcludeKeywords(baseline.getExcludeKeywords() != null
                        ? new ArrayList<>(baseline.getExcludeKeywords()) : new ArrayList<>());
                seed.setUnseenWarnDays(baseline.getUnseenWarnDays());
                seed.setUnseenDemoteDays(baseline.getUnseenDemoteDays());
            }

            // 应用行业/人群冷启动预设（如 FRESH_GRAD / PRODUCT_OPS / FINANCE_HR 等）
            if (req.getIndustryPreset() != null && !req.getIndustryPreset().isBlank()) {
                applyIndustryPreset(seed, req.getIndustryPreset().trim());
            }
        }

        // 2. 若绑定了母版简历且勾选套用母版识别结果
        Long boundResumeId = validateMasterResumeId(req.getResumeId());
        if (boundResumeId != null) {
            seed.setActiveResumeId(boundResumeId);
            if (req.isApplyResumeDraft() && userResumeService != null) {
                try {
                    UserResumeService.ResumeDetailResult detail = userResumeService.getResumeDetail(boundResumeId);
                    ParsedResumeDraftDto draft = detail.draft();
                    if (draft != null) {
                        if (draft.getCoreSkills() != null && !draft.getCoreSkills().isEmpty()) {
                            seed.setCoreSkills(new ArrayList<>(draft.getCoreSkills()));
                        }
                        if (draft.getBonusSkills() != null && !draft.getBonusSkills().isEmpty()) {
                            seed.setBonusSkills(new ArrayList<>(draft.getBonusSkills()));
                        }
                        if (draft.getSuggestedTargetLevels() != null && !draft.getSuggestedTargetLevels().isEmpty()) {
                            seed.setTargetLevels(new ArrayList<>(draft.getSuggestedTargetLevels()));
                            seed.setTargetLevel(draft.getSuggestedTargetLevels().get(0));
                        }
                        if (draft.getExpectedSalaryMinK() != null && draft.getExpectedSalaryMinK() > 0) {
                            seed.setExpectedSalaryMinK(draft.getExpectedSalaryMinK());
                        }
                        if (draft.getExpectedSalaryMaxK() != null && draft.getExpectedSalaryMaxK() > 0) {
                            seed.setExpectedSalaryMaxK(draft.getExpectedSalaryMaxK());
                        }
                        if (seed.getExpectedSalaryMinK() != null && (seed.getHardFloorSalaryK() == null
                                || seed.getHardFloorSalaryK() > seed.getExpectedSalaryMinK())) {
                            seed.setHardFloorSalaryK(Math.max(1, (int) Math.floor(seed.getExpectedSalaryMinK() * 0.85)));
                        }
                        if ((seed.getUserDegree() == null || seed.getUserDegree().isBlank())
                                && draft.getUserDegree() != null && !draft.getUserDegree().isBlank()) {
                            seed.setUserDegree(draft.getUserDegree());
                        }
                        if ((seed.getHomeCity() == null || seed.getHomeCity().isBlank())
                                && draft.getHomeCity() != null && !draft.getHomeCity().isBlank()) {
                            seed.setHomeCity(draft.getHomeCity());
                        }
                        String md = draft.getStructuredMarkdown() != null && !draft.getStructuredMarkdown().isBlank()
                                ? draft.getStructuredMarkdown() : detail.sanitizedText();
                        if (md != null && !md.isBlank()) {
                            seed.setResumeText(md);
                        }
                    }
                    if (detail.summaryText() != null && !detail.summaryText().isBlank()) {
                        seed.setGreetingIntroduce(detail.summaryText());
                    }
                } catch (Exception e) {
                    log.debug("新建求职岗位套用母版草稿失败 (resumeId={}): {}", boundResumeId, e.getMessage());
                }
            }
        }

        // 3. 确定搜索词（显式传入 > 预设 > 岗位名称本身）
        List<String> keywords = cleanKeywords(req.getSearchKeywords());
        if (keywords.isEmpty()) {
            keywords = List.of(cleanName);
        }
        final List<String> finalKeywords = new ArrayList<>(keywords);
        seed.setTargetRoles(new ArrayList<>(finalKeywords));

        List<String> platforms = normalizePlatforms(req.getPlatforms(), req.getPlatforms() != null);
        String colorTag = normalizeColor(req.getColorTag(), listTrackEntitiesRaw().size());
        int priority = req.getPriority() != null ? Math.max(1, Math.min(999, req.getPriority())) : 100 + listTrackEntitiesRaw().size() * 10;
        int quotaWeight = req.getQuotaWeight() != null ? Math.max(1, Math.min(5, req.getQuotaWeight())) : 1;

        PreferenceProfileDto createdProfile = preferenceProfileService.createProfile(seed, false);

        JobTrackEntity created = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    LocalDateTime now = LocalDateTime.now();
                    JobTrackEntity entity = new JobTrackEntity();
                    entity.setName(cleanName);
                    entity.setColorTag(colorTag);
                    entity.setEnabled(Boolean.FALSE.equals(req.getEnabled()) ? 0 : 1);
                    entity.setIsDefault(0);
                    entity.setPriority(priority);
                    entity.setQuotaWeight(quotaWeight);
                    entity.setResumeId(boundResumeId);
                    entity.setProfileId(createdProfile.getId());
                    entity.setPlatformsJson(toJsonArray(platforms));
                    entity.setSearchKeywordsJson(toJsonArray(finalKeywords));
                    entity.setSayHiOverride(sanitizeGreeting(req.getSayHiOverride()));
                    entity.setAutoGreet(Boolean.TRUE.equals(req.getAutoGreet()) ? 1 : 0);
                    entity.setCreatedAt(now);
                    entity.setUpdatedAt(now);
                    jobTrackMapper.insert(entity);
                    return entity;
                }
        );

        log.info("已新建求职岗位 Track #{}「{}」(profileId={}, resumeId={}, platforms={})",
                created.getId(), created.getName(), created.getProfileId(), created.getResumeId(), platforms);
        return getTrackDto(created.getId());
    }

    public JobTrackDto duplicateTrack(Long sourceTrackId, String newName) {
        JobTrackEntity src = requireTrackEntity(sourceTrackId);
        String name = sanitizeName(newName);
        if (name.isBlank()) {
            name = trimLen(src.getName() + "（副本）", 32);
        }
        return createTrack(CreateJobTrackRequest.builder()
                .name(name)
                .colorTag(nextColorAfter(src.getColorTag()))
                .enabled(true)
                .quotaWeight(src.getQuotaWeight())
                .resumeId(src.getResumeId())
                .platforms(resolveStoredPlatforms(src.getPlatformsJson()))
                .searchKeywords(parseStringList(src.getSearchKeywordsJson()))
                .sayHiOverride(src.getSayHiOverride())
                .autoGreet(false)
                .inheritBaseline(false)
                .cloneFromTrackId(src.getId())
                .applyResumeDraft(false)
                .build());
    }

    public JobTrackDto updateTrack(Long trackId, UpdateJobTrackRequest req) {
        if (req == null) return getTrackDto(trackId);
        JobTrackEntity updated = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    JobTrackEntity cur = requireTrackEntity(trackId);
                    if (req.getName() != null) {
                        String n = sanitizeName(req.getName());
                        if (n.isBlank()) throw new IllegalArgumentException("求职岗位名称不能为空");
                        cur.setName(n);
                    }
                    if (req.getColorTag() != null && JobTrackModels.VALID_COLORS.contains(req.getColorTag().trim())) {
                        cur.setColorTag(req.getColorTag().trim());
                    }
                    if (req.getEnabled() != null) {
                        cur.setEnabled(req.getEnabled() ? 1 : 0);
                    }
                    if (req.getPriority() != null) {
                        cur.setPriority(Math.max(1, Math.min(999, req.getPriority())));
                    }
                    if (req.getQuotaWeight() != null) {
                        cur.setQuotaWeight(Math.max(1, Math.min(5, req.getQuotaWeight())));
                    }
                    if (Boolean.TRUE.equals(req.getClearResume())) {
                        cur.setResumeId(null);
                    } else if (req.getResumeId() != null) {
                        cur.setResumeId(validateMasterResumeId(req.getResumeId()));
                    }
                    if (req.getPlatforms() != null) {
                        cur.setPlatformsJson(toJsonArray(normalizePlatforms(req.getPlatforms(), true)));
                    }
                    if (req.getSearchKeywords() != null) {
                        List<String> kws = cleanKeywords(req.getSearchKeywords());
                        cur.setSearchKeywordsJson(toJsonArray(kws));
                    }
                    if (req.getSayHiOverride() != null) {
                        cur.setSayHiOverride(sanitizeGreeting(req.getSayHiOverride()));
                    }
                    if (req.getAutoGreet() != null) {
                        cur.setAutoGreet(req.getAutoGreet() ? 1 : 0);
                    }
                    cur.setUpdatedAt(LocalDateTime.now());
                    UpdateWrapper<JobTrackEntity> write = new UpdateWrapper<JobTrackEntity>().eq("id", trackId);
                    boolean resumeChanged = Boolean.TRUE.equals(req.getClearResume()) || req.getResumeId() != null;
                    if (resumeChanged && cur.getResumeId() == null) {
                        write.set("resume_id", null);
                    }
                    if (req.getSayHiOverride() != null && cur.getSayHiOverride() == null) {
                        write.set("say_hi_override", null);
                    }
                    jobTrackMapper.update(cur, write);
                    if (resumeChanged) {
                        boolean isDefault = Integer.valueOf(1).equals(cur.getIsDefault());
                        preferenceProfileService.updateProfileActiveResumeId(cur.getProfileId(), cur.getResumeId(), isDefault);
                    }
                    if (req.getSearchKeywords() != null) {
                        preferenceProfileService.updateProfileTargetRoles(cur.getProfileId(), parseStringList(cur.getSearchKeywordsJson()));
                    }
                    return cur;
                }
        );
        return getTrackDto(updated.getId());
    }

    /**
     * 切换默认主岗（并同步切换 user_preference_profile.is_active）。
     */
    public JobTrackDto setDefaultTrack(Long trackId) {
        JobTrackEntity target = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    JobTrackEntity cur = requireTrackEntity(trackId);
                    jobTrackMapper.update(null, new UpdateWrapper<JobTrackEntity>()
                            .ne("id", trackId)
                            .eq("is_default", 1)
                            .set("is_default", 0));
                    cur.setIsDefault(1);
                    cur.setEnabled(1);
                    cur.setUpdatedAt(LocalDateTime.now());
                    jobTrackMapper.updateById(cur);
                    preferenceProfileService.setActiveProfileId(cur.getProfileId());
                    if (cur.getResumeId() != null && cur.getResumeId() > 0) {
                        preferenceProfileService.updateProfileActiveResumeId(cur.getProfileId(), cur.getResumeId(), true);
                    }
                    return cur;
                }
        );
        return getTrackDto(target.getId());
    }

    /**
     * 删除求职岗位（至少保留 1 个；若删除默认岗自动顺延给下一个轨道，并清理该轨道独立评分）。
     */
    public void deleteTrack(Long trackId) {
        ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    List<JobTrackEntity> all = listTrackEntitiesRaw();
                    if (all.size() <= 1) {
                        throw new IllegalArgumentException("至少需要保留 1 个求职岗位，无法删除最后一个岗位");
                    }
                    JobTrackEntity target = requireTrackEntity(trackId);
                    boolean wasDefault = Integer.valueOf(1).equals(target.getIsDefault());
                    jobTrackMapper.deleteById(trackId);
                    if (analysisTaskMapper != null) {
                        analysisTaskMapper.update(null, new UpdateWrapper<JobAnalysisTaskEntity>()
                                .eq("track_id", trackId)
                                .in("status", JobAnalysisQueueService.ACTIVE_STATUSES)
                                .set("status", JobAnalysisQueueService.STATUS_CANCELLED)
                                .set("error_message", "求职岗位已删除")
                                .set("finished_at", LocalDateTime.now()));
                    }
                    if (evaluationMapper != null) {
                        evaluationMapper.delete(new QueryWrapper<JobEvaluationEntity>().eq("track_id", trackId));
                    }
                    if (evaluationHistoryMapper != null) {
                        evaluationHistoryMapper.delete(new QueryWrapper<JobEvaluationHistoryEntity>()
                                .eq("track_id", trackId));
                    }
                    if (expectationBindingMapper != null) {
                        expectationBindingMapper.update(null, new UpdateWrapper<com.zeqi.application.scoring.entity.PlatformExpectationBindingEntity>()
                                .eq("track_id", trackId)
                                .set("track_id", null)
                                .set("enabled", 0)
                                .set("dismissed", 1)
                                .set("updated_at", LocalDateTime.now()));
                    }
                    JobTrackEntity nextDefault = null;
                    if (wasDefault) {
                        List<JobTrackEntity> remaining = listTrackEntitiesRaw();
                        if (!remaining.isEmpty()) {
                            nextDefault = remaining.stream()
                                    .filter(t -> Integer.valueOf(1).equals(t.getEnabled()))
                                    .findFirst()
                                    .orElse(remaining.get(0));
                            nextDefault.setIsDefault(1);
                            nextDefault.setEnabled(1);
                            jobTrackMapper.updateById(nextDefault);
                        }
                    }
                    preferenceProfileService.deleteProfileById(target.getProfileId());
                    if (nextDefault != null) preferenceProfileService.setActiveProfileId(nextDefault.getProfileId());
                    return nextDefault;
                }
        );
    }

    /**
     * 当默认轨道在旧 `/api/scoring/profile` 接口中保存了 targetRoles 或 activeResumeId 时，保持 job_track 同步一致。
     */
    public void syncTrackMetadataFromProfile(Long trackId, PreferenceProfileDto profile) {
        if (trackId == null || profile == null) return;
        ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    JobTrackEntity cur = jobTrackMapper.selectById(trackId);
                    if (cur == null) return null;
                    if (profile.getTargetRoles() != null && !profile.getTargetRoles().isEmpty()) {
                        cur.setSearchKeywordsJson(toJsonArray(profile.getTargetRoles()));
                    }
                    if (profile.getActiveResumeId() != null) {
                        cur.setResumeId(profile.getActiveResumeId());
                    }
                    cur.setUpdatedAt(LocalDateTime.now());
                    jobTrackMapper.updateById(cur);
                    return cur;
                }
        );
    }

    /**
     * 查找绑定到指定平台的启用求职岗位，按公平轮转顺序（最久未执行优先，其次 priority ASC, id ASC）排列。
     */
    public List<JobTrackEntity> listEnabledTracksForPlatform(String platform) {
        String norm = ScoringModels.normalizePlatform(platform);
        List<JobTrackEntity> all = listTrackEntities();
        List<JobTrackEntity> matched = new ArrayList<>();
        for (JobTrackEntity t : all) {
            if (!Integer.valueOf(1).equals(t.getEnabled())) continue;
            List<String> plats = resolveStoredPlatforms(t.getPlatformsJson());
            if (plats.contains(norm)) {
                matched.add(t);
            }
        }
        matched.sort(Comparator
                .comparing(JobTrackEntity::getLastRunAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparingInt(t -> t.getPriority() != null ? t.getPriority() : 100)
                .thenComparingLong(t -> t.getId() != null ? t.getId() : Long.MAX_VALUE));
        return matched;
    }

    /**
     * 批量更新指定平台下挂载的求职岗位集合（支持全选、多选、单选及全取消 0 选）。
     */
    public List<JobTrackDto> updatePlatformBindings(String platform, List<Long> trackIds) {
        String norm = ScoringModels.normalizePlatform(platform);
        if (!JobTrackModels.ALL_PLATFORMS.contains(norm)) {
            throw new IllegalArgumentException("不支持的招聘平台: " + platform);
        }
        Set<Long> targetIds = new LinkedHashSet<>();
        if (trackIds != null) {
            for (Long id : trackIds) {
                if (id != null && id > 0) targetIds.add(id);
            }
        }
        ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    ensureDefaultTrackExists();
                    List<JobTrackEntity> all = listTrackEntitiesRaw();
                    LocalDateTime now = LocalDateTime.now();
                    for (JobTrackEntity t : all) {
                        List<String> curPlats = resolveStoredPlatforms(t.getPlatformsJson());
                        boolean shouldBind = targetIds.contains(t.getId());
                        boolean currentlyBound = curPlats.contains(norm);
                        if (shouldBind == currentlyBound) continue;
                        LinkedHashSet<String> next = new LinkedHashSet<>(curPlats);
                        if (shouldBind) {
                            next.add(norm);
                        } else {
                            next.remove(norm);
                        }
                        t.setPlatformsJson(toJsonArray(new ArrayList<>(next)));
                        t.setUpdatedAt(now);
                        jobTrackMapper.updateById(t);
                        // 同步联动该方向名下绑定的平台自选期望启停（不覆盖平台已删或已手动移除条目），确保单开关一致不分裂
                        if (expectationBindingMapper != null) {
                            expectationBindingMapper.update(null, new UpdateWrapper<com.zeqi.application.scoring.entity.PlatformExpectationBindingEntity>()
                                    .eq("platform", norm)
                                    .eq("track_id", t.getId())
                                    .eq("removed_on_platform", 0)
                                    .eq("dismissed", 0)
                                    .set("enabled", shouldBind ? 1 : 0)
                                    .set("updated_at", now));
                        }
                    }
                    return null;
                }
        );
        return listTracks(norm);
    }

    /**
     * 确保指定求职方向已挂载某招聘平台（跨平台同名自动合并或启用平台自选期望时调用，绝不移除已有其他平台）。
     */
    public void ensureTrackBoundToPlatform(Long trackId, String platform) {
        if (trackId == null || trackId <= 0) return;
        String norm = ScoringModels.normalizePlatform(platform);
        if (!JobTrackModels.ALL_PLATFORMS.contains(norm)) return;
        ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    JobTrackEntity entity = jobTrackMapper.selectById(trackId);
                    if (entity == null) return null;
                    List<String> cur = resolveStoredPlatforms(entity.getPlatformsJson());
                    if (cur.contains(norm)) return null;
                    LinkedHashSet<String> next = new LinkedHashSet<>(cur);
                    next.add(norm);
                    entity.setPlatformsJson(toJsonArray(new ArrayList<>(next)));
                    entity.setUpdatedAt(LocalDateTime.now());
                    jobTrackMapper.updateById(entity);
                    return null;
                }
        );
    }

    /**
     * 解析本次平台采集要串行执行的轨道列表：
     * - 指定 explicitTrackId：仅执行该轨道（即使未勾选平台也允许用户手动定向试采）；
     * - 未指定：返回绑定本平台的全部启用轨道（按 Weighted Round-Robin 排序）；若用户全部取消勾选则返回空列表。
     */
    public List<JobTrackEntity> resolveExecutionTracks(String platform, Long explicitTrackId) {
        if (explicitTrackId != null && explicitTrackId > 0) {
            return List.of(requireTrackEntity(explicitTrackId));
        }
        return listEnabledTracksForPlatform(platform);
    }

    public boolean hasExecutableTrack(String platform, Long explicitTrackId) {
        return !resolveExecutionTracks(platform, explicitTrackId).isEmpty();
    }

    /**
     * 按 quota_weight 公平切分单轮详情/扫描预算（预算有限时按执行顺序分配，包含零份额）。
     */
    public static Map<Long, Integer> allocateFairBudgets(List<JobTrackEntity> tracks, int totalLimit) {
        Map<Long, Integer> allocation = new LinkedHashMap<>();
        if (tracks == null || tracks.isEmpty()) return allocation;
        int budget = Math.max(0, totalLimit);
        int guaranteed = Math.min(budget, tracks.size());
        int remaining = budget - guaranteed;
        int weightSum = tracks.stream().mapToInt(JobTrackService::quotaWeight).sum();
        int assigned = 0;
        for (int i = 0; i < tracks.size(); i++) {
            JobTrackEntity track = tracks.get(i);
            int share = (i < guaranteed ? 1 : 0) + (int) ((long) remaining * quotaWeight(track) / weightSum);
            allocation.put(track.getId(), share);
            assigned += share;
        }
        for (JobTrackEntity track : tracks) {
            if (assigned == budget) break;
            allocation.computeIfPresent(track.getId(), (id, share) -> share + 1);
            assigned++;
        }
        return allocation;
    }

    private static int quotaWeight(JobTrackEntity track) {
        return Math.max(1, track.getQuotaWeight() != null ? track.getQuotaWeight() : 1);
    }

    public void markTrackRunCompleted(Long trackId) {
        if (trackId == null || trackId <= 0) return;
        ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeTrackWriteLock,
                () -> {
                    jobTrackMapper.update(null, new UpdateWrapper<JobTrackEntity>()
                            .eq("id", trackId)
                            .set("last_run_at", LocalDateTime.now()));
                    return 1;
                }
        );
    }

    /**
     * 为 Boss 单轨道执行构建运行时 BossConfig 副本（不修改持久化 boss_config，保留账号级风控与登录配置；
     * 城市/薪资/行业/经验/学历/规模/融资/职位类型统一按 Boss 字典表转换为标准编码）。
     */
    public BossConfig buildRuntimeBossConfig(BossConfig base, JobTrackEntity track, PreferenceProfileDto profile) {
        if (base == null || track == null) return base;
        BossConfig copy = new BossConfig();
        copy.setDebugger(base.getDebugger());
        copy.setSayHi(base.getSayHi());
        List<String> trackKeywords = resolveTrackKeywords(track, profile);
        copy.setKeywords(!trackKeywords.isEmpty() ? trackKeywords : base.getKeywords());

        // 1. 城市编码（按 boss_option 字典转为真实编码；未命中保留基础配置，绝不把未解析中文写进 URL）
        copy.setCityCode(base.getCityCode());
        if (profile != null && profile.getHomeCity() != null && !profile.getHomeCity().isBlank()) {
            String bossCityCode = resolveBossCityCode(profile.getHomeCity());
            if (bossCityCode != null && !bossCityCode.isBlank()) {
                copy.setCityCode(List.of(bossCityCode));
            }
        }
        copy.setCustomCityCode(base.getCustomCityCode());

        // 2. 薪资档位（按岗位 expectedSalaryMinK~MaxK 映射 Boss 薪资字典编码；未配置或未命中保留基础配置）
        List<String> mappedBossSalaries = resolveBossSalaryCodes(profile);
        copy.setSalary(!mappedBossSalaries.isEmpty() ? mappedBossSalaries : base.getSalary());

        // 3. 行业 / 经验 / 学历 / 规模 / 融资 / 职位类型（统一转为 Boss 编码）
        List<String> indCodes = resolveBossOptionCodes("industry", profile != null ? profile.getPreferredIndustries() : null);
        copy.setIndustry(!indCodes.isEmpty() ? indCodes : base.getIndustry());

        List<String> expCodes = resolveBossOptionCodes("experience", profile != null ? profile.getPreferredExperiences() : null);
        copy.setExperience(!expCodes.isEmpty() ? expCodes : base.getExperience());

        List<String> degCodes = resolveBossOptionCodes("degree", profile != null ? profile.getPreferredDegrees() : null);
        copy.setDegree(!degCodes.isEmpty() ? degCodes : base.getDegree());

        List<String> scaleCodes = resolveBossOptionCodes("scale", profile != null ? profile.getPreferredScales() : null);
        copy.setScale(!scaleCodes.isEmpty() ? scaleCodes : base.getScale());

        List<String> stageCodes = resolveBossOptionCodes("stage", profile != null ? profile.getPreferredStages() : null);
        copy.setStage(!stageCodes.isEmpty() ? stageCodes : base.getStage());

        String jobTypeCode = resolveBossJobTypeCode(profile != null ? profile.getJobType() : null);
        copy.setJobType(jobTypeCode != null && !jobTypeCode.isBlank() ? jobTypeCode : base.getJobType());

        copy.setEnableAI(base.getEnableAI());
        copy.setFilterDeadHR(profile != null ? Boolean.valueOf(profile.isFilterDeadHr()) : base.getFilterDeadHR());
        copy.setSendImgResume(base.getSendImgResume());
        copy.setExpectedSalary(profile != null && profile.getExpectedSalaryMinK() != null && profile.getExpectedSalaryMaxK() != null
                ? List.of(profile.getExpectedSalaryMinK(), profile.getExpectedSalaryMaxK())
                : base.getExpectedSalary());
        copy.setWaitTime(base.getWaitTime());
        copy.setDeadStatus(base.getDeadStatus());
        copy.setAllowRepeatChat(base.getAllowRepeatChat());
        copy.setRepeatChatMessages(base.getRepeatChatMessages());
        copy.setDailyGreetLimit(base.getDailyGreetLimit());
        copy.setAutoGreet(base.getAutoGreet());
        copy.setMonitorEnabled(base.getMonitorEnabled());
        copy.setMonitorIntervalMinutes(base.getMonitorIntervalMinutes());
        copy.setMonitorActiveHours(base.getMonitorActiveHours());
        copy.setMonitorMaxScan(base.getMonitorMaxScan());
        copy.setFullMaxScan(base.getFullMaxScan());
        copy.setMonitorPreferLatestSort(base.getMonitorPreferLatestSort());
        copy.setMonitorDetailClickLimit(base.getMonitorDetailClickLimit());
        copy.setFullDetailClickLimit(base.getFullDetailClickLimit());
        copy.setFullRefreshExisting(base.getFullRefreshExisting());
        copy.setMonitorDailyDetailLimit(base.getMonitorDailyDetailLimit());
        copy.setMonitorDetailCooldownHours(base.getMonitorDetailCooldownHours());
        copy.setMonitorRescanGrades(base.getMonitorRescanGrades());
        copy.setEnableExpectFeed(base.getEnableExpectFeed());
        copy.setEnableKeywordSearch(base.getEnableKeywordSearch());
        copy.setDefaultResumeId(track.getResumeId() != null ? track.getResumeId() : base.getDefaultResumeId());
        return copy;
    }

    public LiepinConfig buildRuntimeLiepinConfig(LiepinConfig base, JobTrackEntity track, PreferenceProfileDto profile) {
        if (base == null || track == null) return base;
        LiepinConfig copy = new LiepinConfig();
        List<String> kws = resolveTrackKeywords(track, profile);
        copy.setKeywords(!kws.isEmpty() ? kws : base.getKeywords());

        // 城市编码（按 liepin_option 映射为真实城市码；“全国/不限”映射为 ""；若显式配置了城市但字典未命中则退回全国并告警，绝不静默误采默认“上海”）
        String rawLpCity = profile != null ? profile.getHomeCity() : null;
        String lpCity = resolveLiepinCityCode(rawLpCity);
        boolean unresolvedCity = lpCity == null && rawLpCity != null && !rawLpCity.isBlank();
        if (lpCity != null) {
            copy.setCityCode(lpCity);
        } else if (unresolvedCity) {
            log.warn("猎聘城市字典未命中「{}」，本轮按全国纯采集", rawLpCity.trim());
            copy.setCityCode("");
        } else {
            copy.setCityCode(base.getCityCode());
        }

        // 薪资码（格式 minK$maxK，例如 15$25）
        String lpSalary = resolveLiepinSalaryCode(profile);
        copy.setSalary(lpSalary != null ? lpSalary : base.getSalary());

        copy.setAutoDeliver(unresolvedCity ? Boolean.FALSE : base.getAutoDeliver());
        copy.setMonitorEnabled(base.getMonitorEnabled());
        copy.setMonitorIntervalMinutes(base.getMonitorIntervalMinutes());
        copy.setMonitorActiveHours(base.getMonitorActiveHours());
        copy.setMonitorMaxScan(base.getMonitorMaxScan());
        copy.setFullMaxScan(base.getFullMaxScan());
        copy.setMonitorDetailClickLimit(base.getMonitorDetailClickLimit());
        copy.setFullDetailClickLimit(base.getFullDetailClickLimit());
        copy.setFullRefreshExisting(base.getFullRefreshExisting());
        copy.setMonitorDailyDetailLimit(base.getMonitorDailyDetailLimit());
        copy.setMonitorDetailCooldownHours(base.getMonitorDetailCooldownHours());
        copy.setMonitorRescanGrades(base.getMonitorRescanGrades());
        copy.setDailyDeliverLimit(base.getDailyDeliverLimit());
        copy.setEnableExpectFeed(base.getEnableExpectFeed());
        copy.setEnableKeywordSearch(base.getEnableKeywordSearch());
        return copy;
    }

    public ZhilianConfig buildRuntimeZhilianConfig(ZhilianConfig base, JobTrackEntity track, PreferenceProfileDto profile) {
        if (base == null || track == null) return base;
        ZhilianConfig copy = new ZhilianConfig();
        List<String> kws = resolveTrackKeywords(track, profile);
        copy.setKeywords(!kws.isEmpty() ? kws : base.getKeywords());

        // 城市编码（按 zhilian_option 映射为真实城市码；“全国/不限”映射为 "0"；若显式配置了城市但字典未命中则退回全国并告警）
        String rawZlCity = profile != null ? profile.getHomeCity() : null;
        String zlCity = resolveZhilianCityCode(rawZlCity);
        boolean unresolvedCity = zlCity == null && rawZlCity != null && !rawZlCity.isBlank();
        if (zlCity != null) {
            copy.setCityCode(zlCity);
        } else if (unresolvedCity) {
            log.warn("智联城市字典未命中「{}」，本轮按全国纯采集", rawZlCity.trim());
            copy.setCityCode("0");
        } else {
            copy.setCityCode(base.getCityCode());
        }

        // 薪资范围（月薪元逗号分隔，例如 15000,25000）
        String zlSalary = resolveZhilianSalaryRange(profile);
        copy.setSalary(zlSalary != null ? zlSalary : base.getSalary());

        copy.setAutoDeliver(unresolvedCity ? Boolean.FALSE : base.getAutoDeliver());
        copy.setMonitorEnabled(base.getMonitorEnabled());
        copy.setMonitorIntervalMinutes(base.getMonitorIntervalMinutes());
        copy.setMonitorActiveHours(base.getMonitorActiveHours());
        copy.setMonitorMaxScan(base.getMonitorMaxScan());
        copy.setFullMaxScan(base.getFullMaxScan());
        copy.setMonitorDetailClickLimit(base.getMonitorDetailClickLimit());
        copy.setFullDetailClickLimit(base.getFullDetailClickLimit());
        copy.setFullRefreshExisting(base.getFullRefreshExisting());
        copy.setMonitorDailyDetailLimit(base.getMonitorDailyDetailLimit());
        copy.setMonitorDetailCooldownHours(base.getMonitorDetailCooldownHours());
        copy.setMonitorRescanGrades(base.getMonitorRescanGrades());
        copy.setDailyDeliverLimit(base.getDailyDeliverLimit());
        copy.setEnableExpectFeed(base.getEnableExpectFeed());
        copy.setEnableKeywordSearch(base.getEnableKeywordSearch());
        return copy;
    }

    public Job51Config buildRuntimeJob51Config(Job51Config base, JobTrackEntity track, PreferenceProfileDto profile) {
        if (base == null || track == null) return base;
        Job51Config copy = new Job51Config();
        List<String> kws = resolveTrackKeywords(track, profile);
        copy.setKeywords(!kws.isEmpty() ? kws : base.getKeywords());

        // 地区编码列表（按 job51_option 映射为真实地区码；“全国/不限”映射为空列表；若显式配置了城市但字典未命中则退回全国并告警）
        String rawJ51City = profile != null ? profile.getHomeCity() : null;
        List<String> j51Areas = resolveJob51AreaCodes(rawJ51City);
        boolean unresolvedCity = j51Areas == null && rawJ51City != null && !rawJ51City.isBlank();
        if (j51Areas != null) {
            copy.setJobArea(j51Areas);
        } else if (unresolvedCity) {
            log.warn("51job 地区字典未命中「{}」，本轮按全国纯采集", rawJ51City.trim());
            copy.setJobArea(Collections.emptyList());
        } else {
            copy.setJobArea(base.getJobArea());
        }

        // 薪资档位编码列表（按期望区间重叠筛选最多 5 档编码）
        List<String> j51Salaries = resolveJob51SalaryCodes(profile);
        copy.setSalary(!j51Salaries.isEmpty() ? j51Salaries : base.getSalary());

        copy.setAutoDeliver(unresolvedCity ? Boolean.FALSE : base.getAutoDeliver());
        copy.setMonitorEnabled(base.getMonitorEnabled());
        copy.setMonitorIntervalMinutes(base.getMonitorIntervalMinutes());
        copy.setMonitorActiveHours(base.getMonitorActiveHours());
        copy.setMonitorMaxScan(base.getMonitorMaxScan());
        copy.setFullMaxScan(base.getFullMaxScan());
        copy.setMonitorDetailClickLimit(base.getMonitorDetailClickLimit());
        copy.setFullDetailClickLimit(base.getFullDetailClickLimit());
        copy.setFullRefreshExisting(base.getFullRefreshExisting());
        copy.setMonitorDailyDetailLimit(base.getMonitorDailyDetailLimit());
        copy.setMonitorDetailCooldownHours(base.getMonitorDetailCooldownHours());
        copy.setMonitorRescanGrades(base.getMonitorRescanGrades());
        copy.setDailyDeliverLimit(base.getDailyDeliverLimit());
        copy.setEnableExpectFeed(base.getEnableExpectFeed());
        copy.setEnableKeywordSearch(base.getEnableKeywordSearch());
        return copy;
    }

    private String resolveBossCityCode(String rawCity) {
        if (rawCity == null || rawCity.isBlank() || bossService == null) return null;
        String trimmed = rawCity.trim();
        if ("不限".equals(trimmed)) return null;
        if ("全国".equals(trimmed)) return BossService.NATIONWIDE_CITY_CODE;
        String normalized = bossService.normalizeCityToName(trimmed);
        BossOptionEntity opt = bossService.findOptionByTypeAndName("city", normalized);
        if (opt == null && normalized.endsWith("市") && normalized.length() > 1) {
            opt = bossService.findOptionByTypeAndName("city", normalized.substring(0, normalized.length() - 1));
        }
        if (opt == null) {
            opt = bossService.getOptionByTypeAndCode("city", trimmed);
        }
        if (opt != null && opt.getCode() != null && !opt.getCode().isBlank() && !"0".equals(opt.getCode().trim())) {
            return opt.getCode().trim();
        }
        return null;
    }

    private List<String> resolveBossSalaryCodes(PreferenceProfileDto profile) {
        if (profile == null || bossService == null) return Collections.emptyList();
        Integer minK = profile.getExpectedSalaryMinK();
        Integer maxK = profile.getExpectedSalaryMaxK();
        if ((minK == null || minK <= 0) && (maxK == null || maxK <= 0)) {
            return Collections.emptyList();
        }
        List<BossOptionEntity> opts = bossService.getOptionsByType("salary");
        if (opts == null || opts.isEmpty()) return Collections.emptyList();
        List<String> optionNames = opts.stream()
                .map(BossOptionEntity::getName)
                .filter(n -> n != null && !n.isBlank())
                .toList();
        List<String> labels = PreferenceProfileService.mapSalaryRangeToBossLabels(minK, maxK, optionNames);
        return resolveBossOptionCodes("salary", labels);
    }

    private List<String> resolveBossOptionCodes(String type, List<String> names) {
        if (bossService == null || names == null || names.isEmpty()) return Collections.emptyList();
        List<String> filtered = names.stream()
                .filter(s -> s != null && !s.isBlank() && !"不限".equals(s.trim()))
                .map(String::trim)
                .toList();
        if (filtered.isEmpty()) return Collections.emptyList();
        List<String> codes = bossService.toCodes(type, filtered);
        if (codes == null || codes.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> valid = new LinkedHashSet<>();
        for (String c : codes) {
            if (c != null && !c.isBlank() && !"0".equals(c.trim())) {
                valid.add(c.trim());
            }
        }
        return new ArrayList<>(valid);
    }

    private String resolveBossJobTypeCode(String rawJobType) {
        if (bossService == null || rawJobType == null || rawJobType.isBlank()) return null;
        String trimmed = rawJobType.trim();
        if ("不限".equals(trimmed)) return com.zeqi.worker.utils.Constant.UNLIMITED_CODE;
        BossOptionEntity byCode = bossService.getOptionByTypeAndCode("jobType", trimmed);
        if (byCode != null && byCode.getCode() != null && !byCode.getCode().isBlank()) {
            return byCode.getCode().trim();
        }
        BossOptionEntity byName = bossService.findOptionByTypeAndName("jobType", trimmed);
        if (byName != null && byName.getCode() != null && !byName.getCode().isBlank()) {
            return byName.getCode().trim();
        }
        return null;
    }

    private String resolveLiepinCityCode(String rawCity) {
        if (rawCity == null || rawCity.isBlank()) return null;
        String trimmed = rawCity.trim();
        if ("不限".equals(trimmed) || "全国".equals(trimmed)) return "";
        if (trimmed.chars().allMatch(Character::isDigit)) return trimmed;
        if (liepinService == null) return null;
        String code = liepinService.getCodeByTypeAndName("city", trimmed);
        if (code == null || code.isBlank()) {
            String alias = trimmed.endsWith("市") && trimmed.length() > 1
                    ? trimmed.substring(0, trimmed.length() - 1) : trimmed + "市";
            code = liepinService.getCodeByTypeAndName("city", alias);
        }
        return (code != null && !code.isBlank()) ? code.trim() : null;
    }

    private static String resolveLiepinSalaryCode(PreferenceProfileDto profile) {
        if (profile == null) return null;
        Integer minK = profile.getExpectedSalaryMinK();
        Integer maxK = profile.getExpectedSalaryMaxK();
        if (minK != null && minK > 0) {
            int effMax = (maxK != null && maxK >= minK) ? maxK : (minK + 15);
            return minK + "$" + effMax;
        }
        return null;
    }

    private String resolveZhilianCityCode(String rawCity) {
        if (rawCity == null || rawCity.isBlank()) return null;
        String trimmed = rawCity.trim();
        if ("不限".equals(trimmed) || "全国".equals(trimmed)) return "0";
        if (trimmed.chars().allMatch(Character::isDigit)) return trimmed;
        if (zhilianService == null) return null;
        String code = zhilianService.getCodeByTypeAndName("city", trimmed);
        if ((code == null || code.isBlank()) && trimmed.endsWith("市") && trimmed.length() > 1) {
            code = zhilianService.getCodeByTypeAndName("city", trimmed.substring(0, trimmed.length() - 1));
        }
        return (code != null && !code.isBlank()) ? code.trim() : null;
    }

    private static String resolveZhilianSalaryRange(PreferenceProfileDto profile) {
        if (profile == null) return null;
        Integer minK = profile.getExpectedSalaryMinK();
        Integer maxK = profile.getExpectedSalaryMaxK();
        if (minK != null && minK > 0) {
            int effMax = (maxK != null && maxK >= minK) ? maxK : (minK + 10);
            return (minK * 1000) + "," + (effMax * 1000);
        }
        return null;
    }

    private List<String> resolveJob51AreaCodes(String rawCity) {
        if (rawCity == null || rawCity.isBlank()) return null;
        String trimmed = rawCity.trim();
        if ("不限".equals(trimmed) || "全国".equals(trimmed)) return Collections.emptyList();
        if (trimmed.chars().allMatch(Character::isDigit)) return List.of(trimmed);
        if (job51Service == null) return null;
        String stripped = trimmed.endsWith("市") && trimmed.length() > 1
                ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        List<Job51OptionEntity> opts = job51Service.getOptionsByType("jobArea");
        if (opts != null) {
            for (Job51OptionEntity opt : opts) {
                if (opt == null || opt.getCode() == null || opt.getCode().isBlank()) continue;
                String name = opt.getName() != null ? opt.getName().trim() : "";
                if (trimmed.equals(name) || stripped.equals(name.replaceFirst("市$", "")) || trimmed.equals(opt.getCode().trim())) {
                    String code = opt.getCode().trim();
                    if (!"0".equals(code)) return List.of(code);
                }
            }
        }
        String norm = job51Service.normalizeOptionCode("jobArea", trimmed);
        if (norm != null && !norm.isBlank() && !"0".equals(norm) && !norm.equals(trimmed) && !norm.equals(stripped)) {
            return List.of(norm.trim());
        }
        return null;
    }

    private List<String> resolveJob51SalaryCodes(PreferenceProfileDto profile) {
        if (profile == null || job51Service == null) return Collections.emptyList();
        Integer minK = profile.getExpectedSalaryMinK();
        Integer maxK = profile.getExpectedSalaryMaxK();
        if (minK == null || minK <= 0) return Collections.emptyList();
        int effMax = (maxK != null && maxK >= minK) ? maxK : (minK + 15);
        List<Job51OptionEntity> opts = job51Service.getOptionsByType("salary");
        if (opts == null || opts.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        for (Job51OptionEntity opt : opts) {
            if (opt == null || opt.getName() == null || opt.getCode() == null || opt.getCode().isBlank()) continue;
            BossService.SalaryInfo parsed = BossService.parseSalary(opt.getName());
            if (parsed != null && parsed.minK != null && parsed.maxK != null) {
                if (parsed.maxK >= minK && parsed.minK <= effMax) {
                    codes.add(opt.getCode().trim());
                    if (codes.size() >= 5) break;
                }
            }
        }
        return new ArrayList<>(codes);
    }

    public static List<String> resolveTrackKeywords(JobTrackEntity track, PreferenceProfileDto profile) {
        List<String> kws = parseStringList(track != null ? track.getSearchKeywordsJson() : null);
        if (!kws.isEmpty()) return kws;
        if (profile != null && profile.getTargetRoles() != null && !profile.getTargetRoles().isEmpty()) {
            return cleanKeywords(profile.getTargetRoles());
        }
        return Collections.emptyList();
    }

    // ==================== track_ids_json 公共合并与解析工具 ====================

    public static List<Long> parseTrackIds(String json) {
        if (json == null || json.isBlank()) return Collections.emptyList();
        LinkedHashSet<Long> set = new LinkedHashSet<>();
        String trimmed = json.trim();
        try {
            if (trimmed.startsWith("[")) {
                JSONArray arr = new JSONArray(trimmed);
                for (int i = 0; i < arr.length(); i++) {
                    long v = arr.optLong(i, -1L);
                    if (v > 0) set.add(v);
                }
                return new ArrayList<>(set);
            }
        } catch (Exception ignore) {}
        for (String token : trimmed.replace("[", "").replace("]", "").split("[,，\\s]+")) {
            if (token.isBlank()) continue;
            try {
                long v = Long.parseLong(token.trim());
                if (v > 0) set.add(v);
            } catch (NumberFormatException ignore) {}
        }
        return new ArrayList<>(set);
    }

    public static String mergeTrackIdsJson(String existingJson, Long incomingTrackId) {
        if (incomingTrackId == null || incomingTrackId <= 0) {
            return existingJson;
        }
        LinkedHashSet<Long> merged = new LinkedHashSet<>(parseTrackIds(existingJson));
        merged.add(incomingTrackId);
        JSONArray arr = new JSONArray();
        for (Long id : merged) arr.put(id);
        return arr.toString();
    }

    public static String mergeTrackIdsJsonList(String existingJson, String incomingJson) {
        LinkedHashSet<Long> merged = new LinkedHashSet<>(parseTrackIds(existingJson));
        merged.addAll(parseTrackIds(incomingJson));
        if (merged.isEmpty()) return null;
        JSONArray arr = new JSONArray();
        for (Long id : merged) arr.put(id);
        return arr.toString();
    }

    /**
     * 判断一条岗位是否归属于指定求职轨道：
     * 1. 若岗位记录了 track_ids_json，则精确判定是否包含 trackId；
     * 2. 若历史岗位尚未写入 track_ids_json，则归属默认主岗，或按搜索词交集平滑匹配。
     */
    public static boolean jobBelongsToTrack(
            BossJobDataEntity job,
            Long trackId,
            Long defaultTrackId,
            List<String> trackKeywords
    ) {
        if (trackId == null || trackId <= 0) return true;
        if (job == null) return false;
        List<Long> ids = parseTrackIds(job.getTrackIdsJson());
        if (!ids.isEmpty()) {
            return ids.contains(trackId);
        }
        if (Objects.equals(trackId, defaultTrackId)) {
            return true;
        }
        if (trackKeywords != null && !trackKeywords.isEmpty()) {
            List<String> jobKws = BossService.parseSearchKeywords(job.getSearchKeywords());
            for (String jk : jobKws) {
                for (String tk : trackKeywords) {
                    if (jk.equalsIgnoreCase(tk)) return true;
                }
            }
        }
        return false;
    }

    static List<Long> matchingTrackIds(BossJobDataEntity job, long defaultTrackId, Map<Long, List<String>> keywordsByTrack) {
        if (keywordsByTrack.isEmpty()) return List.of(defaultTrackId);
        List<Long> collected = parseTrackIds(job.getTrackIdsJson());
        if (!collected.isEmpty()) return collected.stream().filter(keywordsByTrack::containsKey).toList();
        return keywordsByTrack.keySet().stream()
                .filter(trackId -> jobBelongsToTrack(job, trackId, defaultTrackId, keywordsByTrack.get(trackId)))
                .toList();
    }

    Map<Long, List<String>> trackKeywordsById() {
        Map<Long, List<String>> keywords = new LinkedHashMap<>();
        for (JobTrackEntity track : listTrackEntities()) {
            keywords.put(track.getId(), resolveTrackKeywords(track, preferenceProfileService.getProfileById(track.getProfileId())));
        }
        return keywords;
    }

    // ==================== 内部工具方法 ====================

    private JobTrackDto toDto(
            JobTrackEntity e,
            UserResumeEntity resume,
            long matchedCount,
            long sCount,
            long aCount
    ) {
        PreferenceProfileDto prof = e.getProfileId() != null ? preferenceProfileService.getProfileById(e.getProfileId()) : null;
        boolean hasImg = false;
        if (resume != null && userResumeService != null) {
            hasImg = userResumeService.resolveResumeImagePath(resume).isPresent();
        } else if (resume != null && resume.getImageRelativePath() != null && !resume.getImageRelativePath().isBlank()) {
            hasImg = true;
        }
        List<String> kws = parseStringList(e.getSearchKeywordsJson());
        if (kws.isEmpty() && prof != null && prof.getTargetRoles() != null) {
            kws = new ArrayList<>(prof.getTargetRoles());
        }
        return JobTrackDto.builder()
                .id(e.getId())
                .name(e.getName())
                .colorTag(e.getColorTag() != null ? e.getColorTag() : "celadon")
                .enabled(Integer.valueOf(1).equals(e.getEnabled()))
                .isDefault(Integer.valueOf(1).equals(e.getIsDefault()))
                .priority(e.getPriority() != null ? e.getPriority() : 100)
                .quotaWeight(e.getQuotaWeight() != null ? e.getQuotaWeight() : 1)
                .resumeId(e.getResumeId())
                .resumeTitle(resume != null ? resume.getTitle() : null)
                .resumeHasImage(hasImg)
                .profileId(e.getProfileId())
                .platforms(resolveStoredPlatforms(e.getPlatformsJson()))
                .searchKeywords(kws)
                .sayHiOverride(e.getSayHiOverride())
                .autoGreet(Integer.valueOf(1).equals(e.getAutoGreet()))
                .lastRunAt(e.getLastRunAt())
                .createdAt(e.getCreatedAt())
                .updatedAt(e.getUpdatedAt())
                .matchedJobCount(matchedCount)
                .sGradeCount(sCount)
                .aGradeCount(aCount)
                .expectedSalaryMinK(prof != null ? prof.getExpectedSalaryMinK() : null)
                .expectedSalaryMaxK(prof != null ? prof.getExpectedSalaryMaxK() : null)
                .homeCity(prof != null ? prof.getHomeCity() : null)
                .presetMode(prof != null ? prof.getPresetMode() : "BALANCED")
                .build();
    }

    private List<BossJobDataEntity> loadPlatformJobsQuietly(String platform) {
        try {
            if (adapterRegistry != null && adapterRegistry.find(platform).isPresent()) {
                return adapterRegistry.listScoringViews(platform);
            }
            if (ScoringModels.PLATFORM_BOSS.equals(platform) && bossService != null) {
                return bossService.listAllBossJobs();
            }
        } catch (Exception ignore) {}
        return Collections.emptyList();
    }

    private Long validateMasterResumeId(Long resumeId) {
        if (resumeId == null || resumeId <= 0) return null;
        if (userResumeMapper == null) return resumeId;
        UserResumeEntity entity = userResumeMapper.selectById(resumeId);
        if (entity == null) {
            throw new IllegalArgumentException("所选简历母版不存在，请刷新后重选");
        }
        return entity.getId();
    }

    private static void applyIndustryPreset(PreferenceProfileDto seed, String presetCode) {
        IndustryTrackPresetDto preset = JobTrackModels.defaultIndustryPresets().stream()
                .filter(p -> p.getCode().equalsIgnoreCase(presetCode))
                .findFirst()
                .orElse(null);
        if (preset == null) return;
        seed.setPresetMode(preset.getScoringPresetMode());
        ScoringModels.defaultPresets().stream()
                .filter(p -> p.getCode().equalsIgnoreCase(preset.getScoringPresetMode()))
                .findFirst()
                .ifPresent(p -> {
                    seed.setDimensionStars(new LinkedHashMap<>(p.getStars()));
                    seed.setWeights(new LinkedHashMap<>(p.getWeights()));
                    seed.setSubjectiveRatio(p.getSubjectiveRatio());
                });
        if (!preset.getCoreSkills().isEmpty()) {
            seed.setCoreSkills(new ArrayList<>(preset.getCoreSkills()));
        }
        if (!preset.getBonusSkills().isEmpty()) {
            seed.setBonusSkills(new ArrayList<>(preset.getBonusSkills()));
        }
        if (!preset.getTargetLevels().isEmpty()) {
            seed.setTargetLevels(new ArrayList<>(preset.getTargetLevels()));
            seed.setTargetLevel(preset.getTargetLevels().get(0));
        }
        if (!preset.getExcludeKeywords().isEmpty()) {
            LinkedHashSet<String> mergedExcludes = new LinkedHashSet<>();
            if (seed.getExcludeKeywords() != null) mergedExcludes.addAll(seed.getExcludeKeywords());
            mergedExcludes.addAll(preset.getExcludeKeywords());
            seed.setExcludeKeywords(new ArrayList<>(mergedExcludes));
        }
        if ("FRESH_GRAD".equalsIgnoreCase(presetCode)) {
            seed.setExpectedSalaryMinK(6);
            seed.setExpectedSalaryMaxK(12);
            seed.setHardFloorSalaryK(5);
        }
    }

    private static PreferenceProfileDto copyProfile(PreferenceProfileDto src) {
        if (src == null) return PreferenceProfileDto.builder().build();
        return PreferenceProfileDto.builder()
                .presetMode(src.getPresetMode())
                .targetRoles(src.getTargetRoles() != null ? new ArrayList<>(src.getTargetRoles()) : new ArrayList<>())
                .targetLevel(src.getTargetLevel())
                .targetLevels(src.getTargetLevels() != null ? new ArrayList<>(src.getTargetLevels()) : new ArrayList<>())
                .coreSkills(src.getCoreSkills() != null ? new ArrayList<>(src.getCoreSkills()) : new ArrayList<>())
                .bonusSkills(src.getBonusSkills() != null ? new ArrayList<>(src.getBonusSkills()) : new ArrayList<>())
                .resumeText(src.getResumeText())
                .expectedSalaryMinK(src.getExpectedSalaryMinK())
                .expectedSalaryMaxK(src.getExpectedSalaryMaxK())
                .hardFloorSalaryK(src.getHardFloorSalaryK())
                .homeCity(src.getHomeCity())
                .preferredDistricts(src.getPreferredDistricts() != null ? new ArrayList<>(src.getPreferredDistricts()) : new ArrayList<>())
                .remotePreference(src.getRemotePreference())
                .subjectiveRatio(src.getSubjectiveRatio())
                .dimensionStars(src.getDimensionStars() != null ? new LinkedHashMap<>(src.getDimensionStars()) : new LinkedHashMap<>())
                .weights(src.getWeights() != null ? new LinkedHashMap<>(src.getWeights()) : new LinkedHashMap<>())
                .hardVetoRules(src.getHardVetoRules() != null ? HardVetoRules.builder()
                        .vetoBlacklist(src.getHardVetoRules().isVetoBlacklist())
                        .vetoOutsource(src.getHardVetoRules().isVetoOutsource())
                        .vetoHeadhunter(src.getHardVetoRules().isVetoHeadhunter())
                        .vetoBelowFloorSalary(src.getHardVetoRules().isVetoBelowFloorSalary())
                        .vetoSingleRest(src.getHardVetoRules().isVetoSingleRest())
                        .build() : new HardVetoRules())
                .unseenWarnDays(src.getUnseenWarnDays())
                .unseenDemoteDays(src.getUnseenDemoteDays())
                .syncWithBossConfig(false)
                .preferredIndustries(src.getPreferredIndustries() != null ? new ArrayList<>(src.getPreferredIndustries()) : new ArrayList<>())
                .preferredScales(src.getPreferredScales() != null ? new ArrayList<>(src.getPreferredScales()) : new ArrayList<>())
                .preferredStages(src.getPreferredStages() != null ? new ArrayList<>(src.getPreferredStages()) : new ArrayList<>())
                .preferredDegrees(src.getPreferredDegrees() != null ? new ArrayList<>(src.getPreferredDegrees()) : new ArrayList<>())
                .preferredExperiences(src.getPreferredExperiences() != null ? new ArrayList<>(src.getPreferredExperiences()) : new ArrayList<>())
                .jobType(src.getJobType())
                .filterDeadHr(src.isFilterDeadHr())
                .userDegree(src.getUserDegree())
                .excludeKeywords(src.getExcludeKeywords() != null ? new ArrayList<>(src.getExcludeKeywords()) : new ArrayList<>())
                .activeResumeId(src.getActiveResumeId())
                .greetingIntroduce(src.getGreetingIntroduce())
                .build();
    }

    public static List<String> normalizePlatforms(List<String> raw) {
        return normalizePlatforms(raw, false);
    }

    /**
     * 解析数据库持久化的 platforms_json：
     * - 显式存过 JSON（包括 "[]" 空数组）时严格保留空集合，禁止反填全部平台导致无法取消勾选；
     * - 仅历史存量 null/空串记录回退为全平台默认。
     */
    public static List<String> resolveStoredPlatforms(String platformsJson) {
        boolean explicit = platformsJson != null && !platformsJson.isBlank();
        return normalizePlatforms(parseStringList(platformsJson), explicit);
    }

    public static List<String> normalizePlatforms(List<String> raw, boolean allowEmpty) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        if (raw != null) {
            for (String p : raw) {
                if (p == null || p.isBlank()) continue;
                String norm = ScoringModels.normalizePlatform(p);
                if (JobTrackModels.ALL_PLATFORMS.contains(norm)) {
                    set.add(norm);
                }
            }
        }
        if (set.isEmpty() && !allowEmpty) {
            set.addAll(JobTrackModels.ALL_PLATFORMS);
        }
        return new ArrayList<>(set);
    }

    public static List<String> cleanKeywords(List<String> raw) {
        if (raw == null) return new ArrayList<>();
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String s : raw) {
            if (s == null) continue;
            String clean = CONTROL_CHARS.matcher(s).replaceAll("").trim();
            if (!clean.isEmpty()) {
                set.add(trimLen(clean, 40));
            }
        }
        return new ArrayList<>(set);
    }

    public static List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(json.trim());
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) out.add(s);
            }
            return out;
        } catch (Exception ignore) {
            for (String s : json.split("[,，\\n]+")) {
                String t = s.trim();
                if (!t.isEmpty()) out.add(t);
            }
            return out;
        }
    }

    private static String toJsonArray(List<String> items) {
        JSONArray arr = new JSONArray();
        if (items != null) {
            for (String s : items) {
                if (s != null && !s.isBlank()) arr.put(s.trim());
            }
        }
        return arr.toString();
    }

    private static String sanitizeName(String raw) {
        if (raw == null) return "";
        String clean = CONTROL_CHARS.matcher(raw).replaceAll("").trim();
        return trimLen(clean, 36);
    }

    private static String sanitizeGreeting(String raw) {
        if (raw == null) return null;
        String clean = CONTROL_CHARS.matcher(raw).replaceAll("").trim();
        if (clean.isEmpty()) return null;
        return trimLen(clean, 500);
    }

    private static String normalizeColor(String raw, int index) {
        if (raw != null && JobTrackModels.VALID_COLORS.contains(raw.trim())) {
            return raw.trim();
        }
        return JobTrackModels.VALID_COLORS.get(Math.abs(index) % JobTrackModels.VALID_COLORS.size());
    }

    private static String nextColorAfter(String current) {
        int idx = JobTrackModels.VALID_COLORS.indexOf(current);
        return JobTrackModels.VALID_COLORS.get((idx + 1) % JobTrackModels.VALID_COLORS.size());
    }

    private static String trimLen(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen).trim();
    }
}
