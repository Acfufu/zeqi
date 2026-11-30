package com.zeqi.application.scoring.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.zeqi.application.entity.AiEntity;
import com.zeqi.application.entity.BossConfigEntity;
import com.zeqi.application.scoring.dto.ResumeModels;
import com.zeqi.application.scoring.dto.ResumeModels.ParsedResumeProjectDto;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.dto.ScoringModels.PreferenceProfileDto;
import com.zeqi.application.scoring.entity.JobTrackEntity;
import com.zeqi.application.scoring.entity.UserResumeEntity;
import com.zeqi.application.scoring.mapper.JobTrackMapper;
import com.zeqi.application.scoring.mapper.UserResumeMapper;
import com.zeqi.application.service.AiService;
import com.zeqi.application.service.BossResumeImageService;
import com.zeqi.application.service.BossService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Objects;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * 统一简历解析与线程隔离底座（ResumeResolutionService）。
 * <p>
 * 设计目标：
 * 1. 所有业务模块（Boss 打招呼/发图、AI 深度研判、Stage 3 一岗一策微调、未来多方向/多线程并发任务）
 *    均通过本服务解析出不可变的 {@link ResolvedResumeSnapshot}，彻底消除全局单例竞争；
 * 2. 解析优先级严格确定且预留多赛道路由插槽：
 *    EXPLICIT(显式指定 resumeId) -> JOB_TAILORED(本岗定制) -> KEYWORD_RULE(方向/轨道路由预留) -> PLATFORM_DEFAULT(平台默认简历)
 *    -> ACTIVE_RESUME(全局活跃简历) -> LEGACY_FALLBACK(历史 resume_text / 旧单图兜底)。
 */
@Slf4j
@Service
public class ResumeResolutionService {

    public static final String SOURCE_EXPLICIT = "EXPLICIT";
    public static final String SOURCE_JOB_TAILORED = "JOB_TAILORED";
    public static final String SOURCE_TRACK_BOUND = "TRACK_BOUND";
    public static final String SOURCE_KEYWORD_RULE = SOURCE_TRACK_BOUND;
    public static final String SOURCE_PLATFORM_DEFAULT = "PLATFORM_DEFAULT";
    public static final String SOURCE_ACTIVE_RESUME = "ACTIVE_RESUME";
    public static final String SOURCE_LEGACY_FALLBACK = "LEGACY_FALLBACK";

    /**
     * 简历解析上下文（无状态输入参数，适用于单次操作、岗位定制匹配及未来多方向并发线程）。
     */
    public record ResumeContext(
            Long explicitResumeId,
            String platform,
            Long jobId,
            String sourceKeyword,
            String jobName,
            String trackId
    ) {
        public ResumeContext(Long explicitResumeId, String platform, String sourceKeyword, String jobName, String trackId) {
            this(explicitResumeId, platform, null, sourceKeyword, jobName, trackId);
        }

        public static ResumeContext ofExplicit(Long resumeId, String platform) {
            return new ResumeContext(resumeId, platform, null, null, null, null);
        }

        public static ResumeContext forPlatform(String platform, String sourceKeyword, String jobName) {
            return new ResumeContext(null, platform, null, sourceKeyword, jobName, null);
        }

        public static ResumeContext forJob(String platform, Long jobId, String sourceKeyword, String jobName) {
            return new ResumeContext(null, platform, jobId, sourceKeyword, jobName, null);
        }

        public static ResumeContext forJobAndTrack(String platform, Long jobId, Long trackId, String sourceKeyword, String jobName) {
            return new ResumeContext(null, platform, jobId, sourceKeyword, jobName, trackId != null && trackId > 0 ? String.valueOf(trackId) : null);
        }

        public static ResumeContext defaultGlobal() {
            return new ResumeContext(null, null, null, null, null, null);
        }
    }

    /**
     * 不可变简历解析快照：单次打招呼、单条评估或单条赛道线程持有各自快照，天然线程安全不串图、不串话术。
     */
    public record ResolvedResumeSnapshot(
            Long resumeId,
            String title,
            String source,
            String sanitizedResumeText,
            String directGreetingText,
            String aiBackgroundIntroduce,
            Long trackId,
            Path imagePath,
            String imageUrl,
            List<ParsedResumeProjectDto> projects
    ) {
        public boolean hasImage() {
            return imagePath != null;
        }

        public ResumePreview preview() {
            return new ResumePreview(resumeId, title, source, hasImage(), imageUrl, directGreetingText,
                    new PreviewSelection(resumeId, trackId, source, hasImage() ? imageDigest(readImageBytes()) : null));
        }

        public byte[] readImageBytes() {
            try {
                return Files.readAllBytes(imagePath);
            } catch (IOException e) {
                throw new IllegalArgumentException("图片简历已变更，请重新预览后再试", e);
            }
        }

        /** 确认单条投递使用的仍是预览中的解析结果，返回经核对的图片内容。 */
        public byte[] confirmPreview(PreviewSelection expected, boolean sendImage) {
            if (!Objects.equals(expected.resumeId(), resumeId) || !Objects.equals(expected.trackId(), trackId)
                    || !Objects.equals(expected.source(), source)) {
                throw new IllegalArgumentException("匹配的简历已变更，请重新预览后再试");
            }
            if (!sendImage) return null;
            byte[] image = hasImage() ? readImageBytes() : null;
            if (image == null || !Objects.equals(expected.imageSha256(), imageDigest(image))) {
                throw new IllegalArgumentException("图片简历已变更，请重新预览后再试");
            }
            return image;
        }
    }

    public record ResumePreview(Long resumeId, String title, String source, boolean hasImage, String imageUrl,
                                String directGreetingText, PreviewSelection selection) {}

    public record PreviewSelection(Long resumeId, Long trackId, String source, String imageSha256) {}

    private static String imageDigest(byte[] image) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static class SelectedResumeMissingException extends IllegalArgumentException {
        public SelectedResumeMissingException() {
            super("所选简历已不存在，请重新选择后再试");
        }
    }

    private final UserResumeMapper userResumeMapper;
    private final UserResumeService userResumeService;
    private final PreferenceProfileService preferenceProfileService;

    @Autowired(required = false)
    private BossService bossService;

    @Autowired(required = false)
    private BossResumeImageService bossResumeImageService;

    @Autowired(required = false)
    private AiService aiService;

    @Autowired(required = false)
    private JobTrackMapper jobTrackMapper;

    public void setJobTrackMapperForTesting(JobTrackMapper jobTrackMapper) {
        this.jobTrackMapper = jobTrackMapper;
    }

    private record TrackMatchResult(JobTrackEntity track, UserResumeEntity resume) {}

    @Autowired
    public ResumeResolutionService(
            UserResumeMapper userResumeMapper,
            UserResumeService userResumeService,
            PreferenceProfileService preferenceProfileService
    ) {
        this.userResumeMapper = userResumeMapper;
        this.userResumeService = userResumeService;
        this.preferenceProfileService = preferenceProfileService;
    }

    public ResolvedResumeSnapshot resolve(ResumeContext context) {
        return resolve(context, this::resolvePlatformDefault);
    }

    /** 设置表单可预览尚未保存的平台默认值，空值表示跟随全局默认。 */
    public ResolvedResumeSnapshot previewPlatformDefault(String platform, Long defaultResumeId) {
        return resolve(ResumeContext.forPlatform(platform, null, null), ignored ->
                defaultResumeId != null && userResumeMapper != null ? userResumeMapper.selectById(defaultResumeId) : null);
    }

    private ResolvedResumeSnapshot resolve(ResumeContext context, Function<String, UserResumeEntity> platformDefaultLookup) {
        ResumeContext ctx = context != null ? context : ResumeContext.defaultGlobal();
        TrackMatchResult trackMatch = resolveTrackMatch(ctx);
        JobTrackEntity track = trackMatch != null ? trackMatch.track() : null;
        Long trackId = track != null ? track.getId() : null;
        String trackSayHiOverride = track != null ? track.getSayHiOverride() : null;
        PreferenceProfileDto profile = safeLoadProfile(track);

        // 1. 最高优先级：单次请求 / 指定线程显式传入的 resumeId
        if (ctx.explicitResumeId() != null) {
            UserResumeEntity explicit = userResumeMapper != null && ctx.explicitResumeId() > 0
                    ? userResumeMapper.selectById(ctx.explicitResumeId()) : null;
            if (explicit == null) throw new SelectedResumeMissingException();
            return buildFromEntity(explicit, SOURCE_EXPLICIT, profile, false, trackId, trackSayHiOverride);
        }

        // 2. 岗位专属定制版简历（用户在简历中心为该岗位专门定制并保存的版本）
        if (ctx.jobId() != null && ctx.jobId() > 0 && userResumeService != null) {
            UserResumeEntity tailored = userResumeService.findTailoredResumeForJob(ctx.platform(), ctx.jobId(), trackId);
            if (tailored != null) {
                return buildFromEntity(tailored, SOURCE_JOB_TAILORED, profile, false, trackId, trackSayHiOverride);
            }
        }

        // 3. M1.5：求职岗位（Job Track）绑定母版路由（优先级：显式指定 > 本岗定制 > 岗位轨道绑定 > 平台默认 > 全局默认 > 历史兜底）
        if (trackMatch != null && trackMatch.resume() != null) {
            // 轨道显式绑定母版时严禁静默回退到旧全局单图，避免跨方向发错简历图
            return buildFromEntity(trackMatch.resume(), SOURCE_TRACK_BOUND, profile, false, trackId, trackSayHiOverride);
        }

        // 4. 平台默认绑定简历（如 boss_config.default_resume_id）
        UserResumeEntity platformDefault = platformDefaultLookup.apply(ctx.platform());
        if (platformDefault != null) {
            return buildFromEntity(platformDefault, SOURCE_PLATFORM_DEFAULT, profile, true, trackId, trackSayHiOverride);
        }

        // 5. 全局活跃默认简历（user_preference_profile.active_resume_id 或 is_active=1）
        UserResumeEntity activeEntity = resolveGlobalActive(track == null ? profile : safeLoadProfile(null));
        if (activeEntity != null) {
            return buildFromEntity(activeEntity, SOURCE_ACTIVE_RESUME, profile, true, trackId, trackSayHiOverride);
        }

        // 6. 历史兜底（兼容未上传简历档案的老用户与旧版 data/boss/resume/ 单图）
        return buildLegacyFallback(profile, trackId, trackSayHiOverride);
    }

    /**
     * 方向/轨道路由扩展插槽（点亮为 SOURCE_TRACK_BOUND）：
     * 优先按 ctx.trackId() 精确查找 job_track.resume_id；若未传 trackId 则按关键词匹配启用轨道。
     */
    protected UserResumeEntity resolveByDirectionRule(ResumeContext ctx) {
        TrackMatchResult match = resolveTrackMatch(ctx);
        return match != null ? match.resume() : null;
    }

    private TrackMatchResult resolveTrackMatch(ResumeContext ctx) {
        if (ctx == null) return null;
        JobTrackEntity matchedTrack = null;
        if (ctx.trackId() != null && !ctx.trackId().isBlank()) {
            long tid;
            try {
                tid = Long.parseLong(ctx.trackId().trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("所选求职岗位已不存在");
            }
            matchedTrack = tid > 0 && jobTrackMapper != null ? jobTrackMapper.selectById(tid) : null;
            if (matchedTrack == null) throw new IllegalArgumentException("所选求职岗位已不存在");
        }
        if (jobTrackMapper != null && matchedTrack == null && ctx.sourceKeyword() != null && !ctx.sourceKeyword().isBlank()) {
            String kw = ctx.sourceKeyword().trim();
            String normPlat = ctx.platform() != null && !ctx.platform().isBlank()
                    ? ScoringModels.normalizePlatform(ctx.platform()) : null;
            List<JobTrackEntity> candidates = jobTrackMapper.selectList(
                    new QueryWrapper<JobTrackEntity>().eq("enabled", 1).orderByAsc("priority", "id")
            );
            if (candidates != null) {
                for (JobTrackEntity candidate : candidates) {
                    if (normPlat != null) {
                        List<String> plats = JobTrackService.parseStringList(candidate.getPlatformsJson());
                        if (!plats.isEmpty() && !plats.contains(normPlat)) continue;
                    }
                    List<String> kws = JobTrackService.parseStringList(candidate.getSearchKeywordsJson());
                    boolean hit = kws.stream().anyMatch(k -> k.equalsIgnoreCase(kw));
                    if (hit) {
                        matchedTrack = candidate;
                        break;
                    }
                }
            }
        }
        if (matchedTrack == null) {
            return null;
        }
        UserResumeEntity boundResume = (matchedTrack.getResumeId() != null && matchedTrack.getResumeId() > 0 && userResumeMapper != null)
                ? userResumeMapper.selectById(matchedTrack.getResumeId()) : null;
        return new TrackMatchResult(matchedTrack, boundResume);
    }

    private UserResumeEntity resolvePlatformDefault(String platform) {
        if (userResumeMapper == null || platform == null || platform.isBlank()) {
            return null;
        }
        String norm = platform.trim().toLowerCase(Locale.ROOT);
        if ("boss".equals(norm) && bossService != null) {
            try {
                BossConfigEntity cfg = bossService.getFirstConfig();
                if (cfg != null && cfg.getDefaultResumeId() != null && cfg.getDefaultResumeId() > 0) {
                    return userResumeMapper.selectById(cfg.getDefaultResumeId());
                }
            } catch (Exception e) {
                log.debug("读取 Boss 默认简历配置失败: {}", e.getMessage());
            }
        }
        return null;
    }

    private UserResumeEntity resolveGlobalActive(PreferenceProfileDto profile) {
        if (userResumeMapper == null) {
            return null;
        }
        if (profile != null && profile.getActiveResumeId() != null && profile.getActiveResumeId() > 0) {
            UserResumeEntity linked = userResumeMapper.selectById(profile.getActiveResumeId());
            if (linked != null) {
                return linked;
            }
        }
        return userResumeMapper.selectOne(
                new QueryWrapper<UserResumeEntity>()
                        .eq("is_active", 1)
                        .orderByDesc("updated_at", "id")
                        .last("LIMIT 1")
        );
    }

    private ResolvedResumeSnapshot buildFromEntity(
            UserResumeEntity entity,
            String source,
            PreferenceProfileDto profile,
            boolean allowLegacyImageFallback,
            Long trackId,
            String trackSayHiOverride
    ) {
        String resumeText = ResumeSanitizer.sanitizeForExternalAi(firstNonBlank(
                entity.getStructuredMarkdown(),
                entity.getSanitizedText(),
                allowLegacyImageFallback && profile != null ? profile.getResumeText() : null
        ));
        String directGreeting = firstNonBlank(
                SOURCE_JOB_TAILORED.equals(source) ? entity.getSummaryText() : null, trackSayHiOverride);
        boolean tailored = ResumeModels.KIND_TAILORED.equalsIgnoreCase(entity.getResumeKind());
        UserResumeEntity parent = tailored && entity.getParentResumeId() != null && userResumeMapper != null
                ? userResumeMapper.selectById(entity.getParentResumeId()) : null;
        UserResumeEntity mother = tailored ? parent : entity;
        String aiBackground = resolveAiBackground(mother, profile, resumeText);

        Path imagePath = userResumeService != null
                ? userResumeService.resolveResumeImagePath(entity).orElse(null)
                : null;
        String imageUrl = imagePath != null ? ("/api/resumes/" + entity.getId() + "/image") : null;

        // 岗位优化建议/定制版若用户尚未单独上传专属定稿图，则平滑继承其来源原版母版的配套图片简历
        if (imagePath == null && parent != null && userResumeService != null) {
            imagePath = userResumeService.resolveResumeImagePath(parent).orElse(null);
            if (imagePath != null) imageUrl = "/api/resumes/" + parent.getId() + "/image";
        }

        if (imagePath == null && allowLegacyImageFallback && bossResumeImageService != null) {
            Optional<Path> legacy = bossResumeImageService.getCurrentImagePath();
            if (legacy.isPresent()) {
                imagePath = legacy.get();
                imageUrl = BossResumeImageService.PREVIEW_URL;
            }
        }

        List<ParsedResumeProjectDto> projects = userResumeService != null
                ? userResumeService.extractStructuredProjects(entity)
                : Collections.emptyList();

        return new ResolvedResumeSnapshot(
                entity.getId(),
                entity.getTitle(),
                source,
                resumeText,
                directGreeting,
                aiBackground,
                trackId,
                imagePath,
                imageUrl,
                projects
        );
    }

    private ResolvedResumeSnapshot buildLegacyFallback(PreferenceProfileDto profile, Long trackId, String trackSayHiOverride) {
        String rawResume = profile != null && profile.getResumeText() != null ? profile.getResumeText() : "";
        String sanitizedResume = ResumeSanitizer.sanitizeForExternalAi(rawResume);
        Path legacyImg = bossResumeImageService != null
                ? bossResumeImageService.getCurrentImagePath().orElse(null)
                : null;
        String imageUrl = legacyImg != null ? BossResumeImageService.PREVIEW_URL : null;

        return new ResolvedResumeSnapshot(
                null,
                null,
                SOURCE_LEGACY_FALLBACK,
                sanitizedResume,
                firstNonBlank(trackSayHiOverride),
                resolveAiBackground(null, profile, sanitizedResume),
                trackId,
                legacyImg,
                imageUrl,
                Collections.emptyList()
        );
    }

    private String resolveAiBackground(UserResumeEntity mother, PreferenceProfileDto profile, String sanitizedResume) {
        String background = firstNonBlank(
                mother != null ? mother.getSummaryText() : null,
                profile != null ? profile.getGreetingIntroduce() : null,
                loadLegacyAiIntroduce());
        if (background != null) return ResumeSanitizer.sanitizeForExternalAi(background);
        return sanitizedResume != null && sanitizedResume.length() > 500
                ? sanitizedResume.substring(0, 500).strip() : sanitizedResume;
    }

    private PreferenceProfileDto safeLoadProfile(JobTrackEntity track) {
        if (preferenceProfileService == null) {
            return null;
        }
        try {
            return track != null ? preferenceProfileService.getProfileById(track.getProfileId())
                    : preferenceProfileService.getOrCreateActiveProfile();
        } catch (Exception e) {
            log.debug("读取求职偏好失败: {}", e.getMessage());
            return null;
        }
    }

    private String loadLegacyAiIntroduce() {
        if (aiService == null) {
            return null;
        }
        try {
            AiEntity ai = aiService.getAiConfig();
            if (ai != null && ai.getIntroduce() != null && !ai.getIntroduce().contains("请在此填写")) {
                return ai.getIntroduce().trim();
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    private static String firstNonBlank(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c.trim();
            }
        }
        return null;
    }
}
