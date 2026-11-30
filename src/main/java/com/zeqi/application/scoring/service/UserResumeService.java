package com.zeqi.application.scoring.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.zeqi.application.config.ZeQiRuntimeProperties;
import com.zeqi.application.entity.BossConfigEntity;
import com.zeqi.application.entity.BossJobDataEntity;
import com.zeqi.application.mapper.BossConfigMapper;
import com.zeqi.application.scoring.dto.ResumeModels;
import com.zeqi.application.scoring.dto.ResumeModels.CreateBlankResumeRequest;
import com.zeqi.application.scoring.dto.ResumeModels.DuplicateResumeHintDto;
import com.zeqi.application.scoring.dto.ResumeModels.ParsedResumeDraftDto;
import com.zeqi.application.scoring.dto.ResumeModels.ParsedResumeProjectDto;
import com.zeqi.application.scoring.dto.ResumeModels.ResumeSummaryDto;
import com.zeqi.application.scoring.dto.ResumeModels.SanitizeSummaryDto;
import com.zeqi.application.scoring.dto.ResumeModels.SaveTailoredResumeRequest;
import com.zeqi.application.scoring.dto.ResumeModels.StoredParsePayload;
import com.zeqi.application.scoring.dto.ResumeModels.UpdateResumeContentRequest;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.entity.JobApplicationTrackerEntity;
import com.zeqi.application.scoring.entity.UserPreferenceProfileEntity;
import com.zeqi.application.scoring.entity.UserResumeEntity;
import com.zeqi.application.scoring.mapper.JobApplicationTrackerMapper;
import com.zeqi.application.scoring.mapper.UserPreferenceProfileMapper;
import com.zeqi.application.scoring.mapper.UserResumeMapper;
import com.zeqi.application.scoring.platform.PlatformJobAdapterRegistry;
import com.zeqi.application.service.BossResumeImageService;
import com.zeqi.application.service.BossService;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 本地简历档案中心服务：
 * - 安全落盘到 ZEQI_DATA_DIR/resumes/{resumeId}/source.{ext}（绝不进库、不进 JAR、不入 Git）
 * - SHA-256 重复检测（支持复用或强制新建副本）
 * - 上传与重解析严格不修改 user_preference_profile（只有用户 Diff 确认保存后才回填）
 * - 删除简历时同步清理磁盘目录并解除 active_resume_id 绑定，绝不误清空用户已保存的 resume_text
 */
@Slf4j
@Service
public class UserResumeService {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\u0000-\\u001F\\u007F]");

    private final UserResumeMapper userResumeMapper;
    private final UserPreferenceProfileMapper profileMapper;
    private final ResumeDocumentExtractor documentExtractor;
    private final ResumeParserService parserService;
    private final ZeQiRuntimeProperties runtimeProperties;

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private BossResumeImageService bossResumeImageService;

    @Autowired(required = false)
    private BossConfigMapper bossConfigMapper;

    @Autowired(required = false)
    private com.zeqi.application.scoring.mapper.JobTrackMapper jobTrackMapper;

    @Autowired(required = false)
    private JobApplicationTrackerMapper trackerMapper;

    @Autowired(required = false)
    private BossService bossService;

    @Autowired(required = false)
    private PlatformJobAdapterRegistry adapterRegistry;

    private static final int DEFAULT_RENDER_MAX_PAGES = 4;
    private static final float PDF_RENDER_DPI = 160f;
    private static final int PRIMARY_MAX_WIDTH_PX = 1400;
    private static final int FALLBACK_MAX_WIDTH_PX = 1080;
    private static final int PAGE_DIVIDER_PX = 12;
    private static final long PNG_SWITCH_THRESHOLD_BYTES = 4L * 1024 * 1024;
    private static final long JPEG_DOWNSCALE_THRESHOLD_BYTES = 9L * 1024 * 1024;

    public record UploadResumeResult(
            ResumeSummaryDto resume,
            DuplicateResumeHintDto duplicateOf,
            boolean reusedExisting,
            String extractionStatus,
            String parseMode,
            SanitizeSummaryDto sanitizeSummary,
            ParsedResumeDraftDto draft,
            String sanitizedText,
            List<String> warnings,
            boolean aiFailed
    ) {}

    public record ResumeDetailResult(
            ResumeSummaryDto resume,
            ParsedResumeDraftDto draft,
            String sanitizedText,
            String summaryText,
            SanitizeSummaryDto sanitizeSummary,
            List<String> warnings,
            ResumeModels.ResumeTailorWorkbenchDto tailorReport
    ) {}

    public record ResumeFileInfo(
            Path path,
            String fileName,
            String contentType,
            long size
    ) {}

    public record DeleteResumeResult(
            Long deletedId,
            Long activeResumeId
    ) {}

    public record SyncBossImageResult(
            ResumeSummaryDto resume,
            Map<String, Object> resumeImage,
            int renderedPages,
            int totalPages,
            int width,
            int height,
            String format,
            long sizeBytes,
            List<String> warnings
    ) {}

    public record ActiveResumeStructuredContext(
            Long resumeId,
            String title,
            LocalDateTime updatedAt,
            List<ParsedResumeProjectDto> projects
    ) {}

    @Autowired
    public UserResumeService(
            UserResumeMapper userResumeMapper,
            UserPreferenceProfileMapper profileMapper,
            ResumeDocumentExtractor documentExtractor,
            ResumeParserService parserService,
            ZeQiRuntimeProperties runtimeProperties
    ) {
        this.userResumeMapper = userResumeMapper;
        this.profileMapper = profileMapper;
        this.documentExtractor = documentExtractor;
        this.parserService = parserService;
        this.runtimeProperties = runtimeProperties != null ? runtimeProperties : new ZeQiRuntimeProperties();
    }

    public boolean isAiConfigured() {
        return parserService != null && parserService.isAiConfigured();
    }

    /**
     * 上传本地简历文件，完成安全校验、落盘、本地提取、本地脱敏与双轨结构化识别。
     * 严禁在本方法内修改 user_preference_profile。
     */
    public UploadResumeResult uploadResume(
            MultipartFile file,
            String customTitle,
            boolean useAi,
            boolean forceDuplicate
    ) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的简历文件");
        }
        if (file.getSize() > ResumeDocumentExtractor.MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("简历文件大小不能超过 10MB");
        }

        Path storageDir = resolveStorageDir();
        Files.createDirectories(storageDir);
        Path tempFile = Files.createTempFile(storageDir, "resume-upload-", ".tmp");
        try {
            file.transferTo(tempFile);
            long actualSize = Files.size(tempFile);
            if (actualSize <= 0) {
                throw new IllegalArgumentException("简历文件内容为空");
            }
            if (actualSize > ResumeDocumentExtractor.MAX_FILE_SIZE_BYTES) {
                throw new IllegalArgumentException("简历文件大小不能超过 10MB");
            }

            String cleanFileName = sanitizeFileName(file.getOriginalFilename());
            boolean isPureImageUpload = isImageExtension(extractLowerExtension(cleanFileName));
            String imageFormatIfImage = isPureImageUpload ? detectValidatedImageExtension(tempFile) : null;
            ResumeDocumentExtractor.ExtractionResult extraction = isPureImageUpload
                    ? new ResumeDocumentExtractor.ExtractionResult(
                            imageFormatIfImage,
                            1,
                            ResumeModels.EXTRACT_IMAGE_ONLY,
                            "",
                            0,
                            List.of("已作为纯图片简历建档，可直接用于 Boss 图片简历发送；如需 AI 识别学历与技能，建议同时上传 PDF/Word 版"))
                    : documentExtractor.validateAndExtract(tempFile, cleanFileName);
            String sha256 = computeSha256(tempFile);

            // 检查同 SHA-256 重复原件
            UserResumeEntity existingDup = findLatestBySha256(sha256);
            DuplicateResumeHintDto duplicateHint = existingDup != null ? toDuplicateHint(existingDup) : null;
            if (existingDup != null && !forceDuplicate && hasReadableSourceFile(existingDup)) {
                ResumeDetailResult detail = buildDetailResult(existingDup, getCurrentProfileActiveResumeId());
                List<String> warnings = new ArrayList<>(detail.warnings());
                warnings.addFirst("检测到相同简历原件，已复用已有识别结果");
                return new UploadResumeResult(
                        detail.resume(),
                        duplicateHint,
                        true,
                        existingDup.getExtractionStatus(),
                        existingDup.getParseMode(),
                        detail.sanitizeSummary(),
                        detail.draft(),
                        detail.sanitizedText(),
                        warnings,
                        false
                );
            }

            // 本地脱敏（必须在任何 AI 外发前执行）
            ResumeSanitizer.SanitizeReport sanitizeReport =
                    ResumeSanitizer.sanitizeResumeWithReport(extraction.rawText());

            // 在 SQLite 写锁外执行双轨结构化识别，避免长时间持锁阻塞其他操作
            List<String> allWarnings = new ArrayList<>(extraction.warnings());
            String parseMode;
            String modelUsed = null;
            boolean aiFailed = false;
            ParsedResumeDraftDto draft;
            if (ResumeModels.EXTRACT_OK.equals(extraction.extractionStatus())) {
                ResumeParserService.ParseResult parseResult =
                        parserService.parse(sanitizeReport.sanitizedText(), useAi);
                parseMode = parseResult.parseMode();
                modelUsed = parseResult.modelUsed();
                aiFailed = parseResult.aiFailed();
                draft = parseResult.draft();
                allWarnings.addAll(parseResult.warnings());
            } else {
                parseMode = ResumeModels.PARSE_RAW_ONLY;
                draft = ParsedResumeDraftDto.builder()
                        .structuredMarkdown("")
                        .summaryText("")
                        .build();
            }

            String title = resolveTitle(customTitle, cleanFileName);
            StoredParsePayload payload = StoredParsePayload.builder()
                    .draft(draft)
                    .sanitizeSummary(sanitizeReport.summary())
                    .warnings(allWarnings)
                    .build();
            String payloadJson = toJson(payload);

            // 纯图简历同时初始化独立的投递附件，之后替换附件不影响原件。
            final Path sourceTemp = tempFile;
            final long finalSize = actualSize;
            final String finalParseMode = parseMode;
            final String finalModelUsed = modelUsed;
            final boolean pureImage = isPureImageUpload;
            final String initialRoleTagsJson = toJson(
                    draft.getSuggestedTargetRoles() != null ? draft.getSuggestedTargetRoles() : Collections.emptyList()
            );
            UserResumeEntity savedEntity = ScoringWriteLock.executeInWriteTransaction(
                    transactionManager,
                    this::primeResumeWriteLock,
                    () -> {
                        LocalDateTime now = LocalDateTime.now();
                        UserResumeEntity entity = new UserResumeEntity();
                        entity.setTitle(title);
                        entity.setFileName(cleanFileName);
                        entity.setFileExt(extraction.fileExt());
                        entity.setFileSize(finalSize);
                        entity.setPageCount(extraction.pageCount());
                        entity.setFileSha256(sha256);
                        entity.setRelativePath("pending");
                        entity.setRoleTagsJson(initialRoleTagsJson);
                        entity.setResumeKind(ResumeModels.KIND_MASTER);
                        entity.setExtractionStatus(extraction.extractionStatus());
                        entity.setParseMode(finalParseMode);
                        entity.setModelUsed(finalModelUsed);
                        entity.setRawText(extraction.rawText());
                        entity.setSanitizedText(sanitizeReport.sanitizedText());
                        entity.setStructuredMarkdown(draft.getStructuredMarkdown());
                        entity.setSummaryText(draft.getSummaryText());
                        entity.setParsedProfileJson(payloadJson);
                        entity.setMaskedCount(sanitizeReport.summary().getTotalMasked());
                        entity.setIsActive(0);
                        entity.setCreatedAt(now);
                        entity.setUpdatedAt(now);
                        userResumeMapper.insert(entity);

                        String relPath = entity.getId() + "/source." + extraction.fileExt();
                        String imageRelPath = pureImage ? entity.getId() + "/image." + extraction.fileExt() : null;
                        Path targetPath = resolveSafePath(storageDir, relPath);
                        try {
                            Files.createDirectories(targetPath.getParent());
                            if (pureImage) {
                                Files.copy(sourceTemp, resolveSafePath(storageDir, imageRelPath), StandardCopyOption.REPLACE_EXISTING);
                            }
                            moveReplacing(sourceTemp, targetPath);
                        } catch (IOException ioEx) {
                            throw new IllegalStateException("简历原件写入本地磁盘失败：" + ioEx.getMessage(), ioEx);
                        }

                        UserResumeEntity pathPatch = new UserResumeEntity();
                        pathPatch.setId(entity.getId());
                        pathPatch.setRelativePath(relPath);
                        if (pureImage) {
                            pathPatch.setImageRelativePath(imageRelPath);
                        }
                        userResumeMapper.updateById(pathPatch);
                        entity.setRelativePath(relPath);
                        if (pureImage) {
                            entity.setImageRelativePath(imageRelPath);
                        }
                        return entity;
                    }
            );

            Long activeProfileResumeId = getCurrentProfileActiveResumeId();
            ResumeSummaryDto summaryDto = toSummaryDto(savedEntity, activeProfileResumeId);
            log.info("已上传并解析本地简历档案: id={}, ext={}, size={}, extraction={}, parseMode={}, masked={}",
                    savedEntity.getId(), savedEntity.getFileExt(), savedEntity.getFileSize(),
                    savedEntity.getExtractionStatus(), savedEntity.getParseMode(), savedEntity.getMaskedCount());

            return new UploadResumeResult(
                    summaryDto,
                    duplicateHint,
                    false,
                    savedEntity.getExtractionStatus(),
                    savedEntity.getParseMode(),
                    sanitizeReport.summary(),
                    draft,
                    sanitizeReport.sanitizedText(),
                    allWarnings,
                    aiFailed
            );
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    public long countResumes() {
        Long cnt = userResumeMapper.selectCount(null);
        return cnt != null ? cnt : 0L;
    }

    public long countMasterResumes() {
        Long cnt = userResumeMapper.selectCount(
                new QueryWrapper<UserResumeEntity>()
                        .and(w -> w.isNull("resume_kind").or().eq("resume_kind", ResumeModels.KIND_MASTER))
        );
        return cnt != null ? cnt : 0L;
    }

    public long countTailoredResumes() {
        Long cnt = userResumeMapper.selectCount(
                new QueryWrapper<UserResumeEntity>().eq("resume_kind", ResumeModels.KIND_TAILORED)
        );
        return cnt != null ? cnt : 0L;
    }

    /**
     * 查找针对特定平台岗位已保存的「岗位定制版」简历（最新一条），供投递弹窗与解析底座自动推荐。
     */
    public UserResumeEntity findTailoredResumeForJob(String platform, Long jobId) {
        return findTailoredResumeForJob(platform, jobId, null);
    }

    public UserResumeEntity findTailoredResumeForJob(String platform, Long jobId, Long trackId) {
        if (jobId == null || jobId <= 0) {
            return null;
        }
        QueryWrapper<UserResumeEntity> qw = new QueryWrapper<UserResumeEntity>()
                .eq("resume_kind", ResumeModels.KIND_TAILORED)
                .eq("target_job_id", jobId);
        if (platform != null && !platform.isBlank()) {
            qw.eq("target_platform", normalizeTailorPlatform(platform));
        }
        if (trackId == null) {
            qw.isNull("target_track_id");
        } else {
            qw.eq("target_track_id", trackId);
        }
        qw.orderByDesc("updated_at", "id").last("LIMIT 1");
        return userResumeMapper.selectOne(qw);
    }

    private static String normalizeTailorPlatform(String platform) {
        if (platform == null || platform.isBlank()) return "custom";
        return "custom".equalsIgnoreCase(platform.trim()) ? "custom" : ScoringModels.normalizePlatform(platform);
    }

    /**
     * 列出全部本地简历档案（先母版后定制版，优先活跃项，其次按更新时间倒序）。
     */
    public List<ResumeSummaryDto> listResumes() {
        List<UserResumeEntity> rows = userResumeMapper.selectList(
                new QueryWrapper<UserResumeEntity>().orderByDesc("is_active", "updated_at", "id")
        );
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        Long activeResumeId = getCurrentProfileActiveResumeId();
        List<ResumeSummaryDto> list = new ArrayList<>(rows.size());
        for (UserResumeEntity row : rows) {
            list.add(toSummaryDto(row, activeResumeId));
        }
        enrichTailoredJobStatus(list);
        return list;
    }

    /**
     * 批量删除多份简历记录与磁盘目录（供岗位定制库批量清理已停招/过期版本使用）。
     */
    public List<Long> deleteResumesBatch(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> deleted = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(ids)) {
            if (id == null || id <= 0) continue;
            try {
                deleteResume(id);
                deleted.add(id);
            } catch (NoSuchElementException ignore) {
            }
        }
        return deleted;
    }

    /**
     * 为定制版简历实时注入绑定岗位的投递状态、面试跟进阶段与停招标记（支持多维分组管理与过期清理）。
     */
    private void enrichTailoredJobStatus(List<ResumeSummaryDto> summaries) {
        if (summaries == null || summaries.isEmpty()) {
            return;
        }
        boolean hasBoundJob = false;
        for (ResumeSummaryDto dto : summaries) {
            if (!ResumeModels.KIND_TAILORED.equalsIgnoreCase(dto.getResumeKind())) {
                continue;
            }
            if (dto.getTargetJobId() == null || dto.getTargetJobId() <= 0) {
                dto.setTargetJobStatusBucket("CUSTOM");
                dto.setTargetJobStatusLabel("外部 JD");
                dto.setTargetJobClosed(false);
            } else {
                hasBoundJob = true;
            }
        }
        if (!hasBoundJob) {
            return;
        }

        // 批量加载有效追踪记录（removed_at IS NULL）
        Map<String, JobApplicationTrackerEntity> trackerByKey = new java.util.HashMap<>();
        if (trackerMapper != null) {
            try {
                List<JobApplicationTrackerEntity> trackers = trackerMapper.selectList(
                        new QueryWrapper<JobApplicationTrackerEntity>()
                                .isNull("removed_at")
                                .isNotNull("source_row_id")
                );
                if (trackers != null) {
                    for (JobApplicationTrackerEntity t : trackers) {
                        if (t.getSourceRowId() == null) continue;
                        String p = t.getPlatform() != null && !t.getPlatform().isBlank()
                                ? t.getPlatform().trim().toLowerCase(Locale.ROOT)
                                : ScoringModels.PLATFORM_BOSS;
                        trackerByKey.putIfAbsent(p + ":" + t.getSourceRowId(), t);
                    }
                }
            } catch (Exception e) {
                log.debug("加载定制简历关联投递追踪状态失败: {}", e.getMessage());
            }
        }

        for (ResumeSummaryDto dto : summaries) {
            if (!ResumeModels.KIND_TAILORED.equalsIgnoreCase(dto.getResumeKind())
                    || dto.getTargetJobId() == null || dto.getTargetJobId() <= 0) {
                continue;
            }
            String normPlat = dto.getTargetPlatform() != null && !dto.getTargetPlatform().isBlank()
                    ? ScoringModels.normalizePlatform(dto.getTargetPlatform())
                    : ScoringModels.PLATFORM_BOSS;
            BossJobDataEntity job = loadBoundJobQuietly(normPlat, dto.getTargetJobId());
            if (job != null && job.getSalary() != null && !job.getSalary().isBlank()) {
                dto.setTargetJobSalary(job.getSalary().trim());
            }

            JobApplicationTrackerEntity tracker = trackerByKey.get(normPlat + ":" + dto.getTargetJobId());
            if (tracker != null && tracker.getStage() != null && !tracker.getStage().isBlank()) {
                String st = tracker.getStage().trim().toUpperCase(Locale.ROOT);
                switch (st) {
                    case ApplicationTrackerService.STAGE_OFFER -> {
                        dto.setTargetJobStatusBucket("INTERVIEW");
                        dto.setTargetJobStatusLabel("Offer");
                        dto.setTargetJobClosed(false);
                        continue;
                    }
                    case ApplicationTrackerService.STAGE_INTERVIEWING -> {
                        dto.setTargetJobStatusBucket("INTERVIEW");
                        dto.setTargetJobStatusLabel(
                                tracker.getInterviewRound() != null && !tracker.getInterviewRound().isBlank()
                                        ? "面试中·" + tracker.getInterviewRound().trim()
                                        : "面试中"
                        );
                        dto.setTargetJobClosed(false);
                        continue;
                    }
                    case ApplicationTrackerService.STAGE_INTERVIEW_SCHEDULED -> {
                        dto.setTargetJobStatusBucket("INTERVIEW");
                        dto.setTargetJobStatusLabel("已约面");
                        dto.setTargetJobClosed(false);
                        continue;
                    }
                    case ApplicationTrackerService.STAGE_REJECTED -> {
                        dto.setTargetJobStatusBucket("CLOSED");
                        dto.setTargetJobStatusLabel("已淘汰");
                        dto.setTargetJobClosed(true);
                        continue;
                    }
                    case ApplicationTrackerService.STAGE_WITHDRAWN -> {
                        dto.setTargetJobStatusBucket("CLOSED");
                        dto.setTargetJobStatusLabel("已放弃");
                        dto.setTargetJobClosed(true);
                        continue;
                    }
                    case ApplicationTrackerService.STAGE_REPLIED -> {
                        dto.setTargetJobStatusBucket("DELIVERED");
                        dto.setTargetJobStatusLabel("沟通中");
                        dto.setTargetJobClosed(false);
                        continue;
                    }
                    case ApplicationTrackerService.STAGE_APPLIED -> {
                        dto.setTargetJobStatusBucket("DELIVERED");
                        dto.setTargetJobStatusLabel("已投递");
                        dto.setTargetJobClosed(false);
                        continue;
                    }
                    default -> {}
                }
            }

            if (job == null) {
                dto.setTargetJobStatusBucket("CLOSED");
                dto.setTargetJobStatusLabel("岗位已移除");
                dto.setTargetJobClosed(true);
                continue;
            }
            boolean closed = "CLOSED_CONFIRMED".equalsIgnoreCase(job.getObservationStatus())
                    || Integer.valueOf(1).equals(job.getUserArchived())
                    || Integer.valueOf(1).equals(job.getUserIgnored());
            if (closed) {
                dto.setTargetJobStatusBucket("CLOSED");
                dto.setTargetJobStatusLabel("岗已停招/归档");
                dto.setTargetJobClosed(true);
                continue;
            }
            String ds = job.getDeliveryStatus() != null ? job.getDeliveryStatus().trim() : "";
            if ("已投递".equals(ds) || "沟通中".equals(ds) || "已沟通".equals(ds)) {
                dto.setTargetJobStatusBucket("DELIVERED");
                dto.setTargetJobStatusLabel(ds);
                dto.setTargetJobClosed(false);
            } else {
                dto.setTargetJobStatusBucket("PENDING");
                dto.setTargetJobStatusLabel("待投递");
                dto.setTargetJobClosed(false);
            }
        }
    }

    private BossJobDataEntity loadBoundJobQuietly(String normPlatform, Long jobId) {
        try {
            if (adapterRegistry != null && adapterRegistry.find(normPlatform).isPresent()) {
                return adapterRegistry.getScoringViewById(normPlatform, jobId);
            }
            if (ScoringModels.PLATFORM_BOSS.equals(normPlatform) && bossService != null) {
                return bossService.getBossJobById(jobId);
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    /**
     * 在线新建空白 / 自定义 Markdown 简历母版（无需先准备 PDF/Word 文件）。
     */
    public ResumeDetailResult createBlankResume(CreateBlankResumeRequest req) throws IOException {
        String rawTitle = req != null ? req.getTitle() : null;
        String cleanTitle = resolveTitle(rawTitle, "新建简历模板");
        String defaultMd = """
                # %s

                ## 个人概要
                在这里写下你的核心优势、从业经验与量化成果（200~300字）。

                ## 核心技能
                - 核心技能 1、核心技能 2、核心技能 3

                ## 核心项目与工作经历
                ### 公司 / 项目名称（职位 · 2023.01 - 至今）
                - 负责的核心业务与职责
                - 取得的可量化成果（如 GMV / 转化率 / 效率提升）

                ## 教育背景
                - 本科 / 专业（毕业年份）
                """.formatted(cleanTitle);

        String inputMd = req != null && req.getStructuredMarkdown() != null && !req.getStructuredMarkdown().isBlank()
                ? req.getStructuredMarkdown().trim()
                : defaultMd;
        ResumeSanitizer.SanitizeReport sanitizeReport = ResumeSanitizer.sanitizeResumeWithReport(inputMd);
        String sanitizedMd = truncateLen(sanitizeReport.sanitizedText(), ResumeModels.MAX_STRUCTURED_MARKDOWN_LEN);

        ParsedResumeDraftDto draft;
        if (req != null && req.getDraft() != null) {
            draft = normalizeUserDraft(req.getDraft(), sanitizedMd);
        } else {
            ResumeParserService.ParseResult localParse = parserService.parse(sanitizedMd, false);
            draft = localParse.draft();
            draft.setStructuredMarkdown(sanitizedMd);
        }
        String summaryText = req != null && req.getSummaryText() != null && !req.getSummaryText().isBlank()
                ? truncateLen(ResumeSanitizer.sanitizeForExternalAi(req.getSummaryText().trim()), 500)
                : truncateLen(draft.getSummaryText() != null ? draft.getSummaryText() : "", 500);
        draft.setSummaryText(summaryText);

        List<String> roleTags = normalizeRoleTags(
                req != null && req.getRoleTags() != null ? req.getRoleTags() : draft.getSuggestedTargetRoles()
        );
        StoredParsePayload payload = StoredParsePayload.builder()
                .draft(draft)
                .sanitizeSummary(sanitizeReport.summary())
                .warnings(new ArrayList<>())
                .build();
        String payloadJson = toJson(payload);
        byte[] mdBytes = sanitizedMd.getBytes(StandardCharsets.UTF_8);
        String sha256 = computeSha256Bytes(mdBytes);
        String fileName = cleanTitle.replaceAll("[\\\\/:*?\"<>|]", "_") + ".md";

        Path storageDir = resolveStorageDir();
        Files.createDirectories(storageDir);
        UserResumeEntity saved = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeResumeWriteLock,
                () -> {
                    LocalDateTime now = LocalDateTime.now();
                    UserResumeEntity entity = new UserResumeEntity();
                    entity.setTitle(cleanTitle);
                    entity.setFileName(fileName);
                    entity.setFileExt(ResumeModels.EXT_MD);
                    entity.setFileSize((long) mdBytes.length);
                    entity.setPageCount(1);
                    entity.setFileSha256(sha256);
                    entity.setRelativePath("pending");
                    entity.setRoleTagsJson(toJson(roleTags));
                    entity.setResumeKind(ResumeModels.KIND_MASTER);
                    entity.setExtractionStatus(ResumeModels.EXTRACT_MANUAL);
                    entity.setParseMode(ResumeModels.PARSE_LOCAL_RULE);
                    entity.setRawText(sanitizedMd);
                    entity.setSanitizedText(sanitizedMd);
                    entity.setStructuredMarkdown(sanitizedMd);
                    entity.setSummaryText(summaryText);
                    entity.setParsedProfileJson(payloadJson);
                    entity.setMaskedCount(sanitizeReport.summary().getTotalMasked());
                    entity.setIsActive(0);
                    entity.setCreatedAt(now);
                    entity.setUpdatedAt(now);
                    userResumeMapper.insert(entity);

                    String relPath = entity.getId() + "/source.md";
                    Path target = resolveSafePath(storageDir, relPath);
                    try {
                        Files.createDirectories(target.getParent());
                        Files.write(target, mdBytes);
                    } catch (IOException e) {
                        throw new IllegalStateException("写入新建简历文件失败：" + e.getMessage(), e);
                    }
                    UserResumeEntity patch = new UserResumeEntity();
                    patch.setId(entity.getId());
                    patch.setRelativePath(relPath);
                    userResumeMapper.updateById(patch);
                    entity.setRelativePath(relPath);
                    return entity;
                }
        );
        log.info("已在线新建简历模板: id={}, title={}", saved.getId(), saved.getTitle());
        return buildDetailResult(saved, getCurrentProfileActiveResumeId());
    }

    /**
     * 一键复制/派生已有简历版本（含画像、项目块、正文、打招呼简介、方向标签与配套图片，0 AI 消耗）。
     */
    public ResumeDetailResult duplicateResume(Long sourceId, String customTitle) throws IOException {
        UserResumeEntity src = requireResume(sourceId);
        String newTitle = (customTitle != null && !customTitle.isBlank())
                ? resolveTitle(customTitle, src.getFileName())
                : resolveTitle(src.getTitle() + " - 副本", src.getFileName());
        Path storageDir = resolveStorageDir();
        Files.createDirectories(storageDir);
        Path srcFile = hasReadableSourceFile(src) ? resolveSafePath(storageDir, src.getRelativePath()) : null;
        Path srcImage = resolveResumeImagePath(src).orElse(null);

        UserResumeEntity cloned = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeResumeWriteLock,
                () -> {
                    LocalDateTime now = LocalDateTime.now();
                    UserResumeEntity entity = new UserResumeEntity();
                    entity.setTitle(newTitle);
                    entity.setFileName(src.getFileName());
                    entity.setFileExt(src.getFileExt());
                    entity.setFileSize(src.getFileSize());
                    entity.setPageCount(src.getPageCount());
                    entity.setFileSha256(src.getFileSha256() != null ? src.getFileSha256() : "");
                    entity.setRelativePath("pending");
                    entity.setRoleTagsJson(src.getRoleTagsJson());
                    entity.setResumeKind(ResumeModels.KIND_MASTER);
                    entity.setParentResumeId(src.getId());
                    entity.setExtractionStatus(src.getExtractionStatus());
                    entity.setParseMode(src.getParseMode());
                    entity.setModelUsed(src.getModelUsed());
                    entity.setRawText(src.getRawText());
                    entity.setSanitizedText(src.getSanitizedText());
                    entity.setStructuredMarkdown(src.getStructuredMarkdown());
                    entity.setSummaryText(src.getSummaryText());
                    entity.setParsedProfileJson(src.getParsedProfileJson());
                    entity.setMaskedCount(src.getMaskedCount() != null ? src.getMaskedCount() : 0);
                    entity.setIsActive(0);
                    entity.setCreatedAt(now);
                    entity.setUpdatedAt(now);
                    userResumeMapper.insert(entity);

                    String newRelPath = entity.getId() + "/source." + (src.getFileExt() != null ? src.getFileExt() : "md");
                    String newImgRelPath = null;
                    try {
                        Path dir = resolveSafePath(storageDir, String.valueOf(entity.getId()));
                        Files.createDirectories(dir);
                        if (srcFile != null && Files.isRegularFile(srcFile)) {
                            Files.copy(srcFile, resolveSafePath(storageDir, newRelPath), StandardCopyOption.REPLACE_EXISTING);
                        } else {
                            String fallbackText = src.getStructuredMarkdown() != null ? src.getStructuredMarkdown() : "";
                            Path dst = resolveSafePath(storageDir, entity.getId() + "/source.md");
                            Files.writeString(dst, fallbackText, StandardCharsets.UTF_8);
                            newRelPath = entity.getId() + "/source.md";
                        }
                        if (srcImage != null && Files.isRegularFile(srcImage)) {
                            String imgExt = extractLowerExtension(srcImage.getFileName().toString());
                            if (imgExt.isBlank()) imgExt = "png";
                            newImgRelPath = entity.getId() + "/image." + imgExt;
                            Path dstImg = resolveSafePath(storageDir, newImgRelPath);
                            Files.copy(srcImage, dstImg, StandardCopyOption.REPLACE_EXISTING);
                        }
                    } catch (IOException e) {
                        throw new IllegalStateException("复制简历磁盘文件失败：" + e.getMessage(), e);
                    }

                    UserResumeEntity patch = new UserResumeEntity();
                    patch.setId(entity.getId());
                    patch.setRelativePath(newRelPath);
                    patch.setImageRelativePath(newImgRelPath);
                    userResumeMapper.updateById(patch);
                    entity.setRelativePath(newRelPath);
                    entity.setImageRelativePath(newImgRelPath);
                    return entity;
                }
        );
        log.info("已复制简历版本: sourceId={}, newId={}, title={}", sourceId, cloned.getId(), cloned.getTitle());
        return buildDetailResult(cloned, getCurrentProfileActiveResumeId());
    }

    /**
     * 全面自由编辑简历内容（标题、打招呼简介、方向标签、结构化画像、项目块、Markdown 正文）。
     * 自动走本地脱敏检查，不静默覆写 user_preference_profile。
     */
    public ResumeDetailResult updateResumeContent(Long id, UpdateResumeContentRequest req) throws IOException {
        if (req == null) {
            throw new IllegalArgumentException("编辑请求不能为空");
        }
        UserResumeEntity existing = requireResume(id);
        StoredParsePayload stored = parseStoredPayload(existing.getParsedProfileJson());
        ParsedResumeDraftDto currentDraft = stored != null && stored.getDraft() != null
                ? stored.getDraft()
                : ParsedResumeDraftDto.builder()
                        .structuredMarkdown(existing.getStructuredMarkdown() != null ? existing.getStructuredMarkdown() : "")
                        .summaryText(existing.getSummaryText() != null ? existing.getSummaryText() : "")
                        .build();

        String nextTitle = existing.getTitle();
        if (req.getTitle() != null) {
            String t = CONTROL_CHARS.matcher(req.getTitle()).replaceAll("").trim();
            if (t.isEmpty()) {
                throw new IllegalArgumentException("简历版本名称不能为空");
            }
            nextTitle = t.length() > 60 ? t.substring(0, 60).trim() : t;
        }

        ParsedResumeDraftDto nextDraft = req.getDraft() != null
                ? normalizeUserDraft(req.getDraft(), existing.getStructuredMarkdown())
                : currentDraft;

        String nextSummary = existing.getSummaryText() != null ? existing.getSummaryText() : "";
        if (req.getSummaryText() != null) {
            nextSummary = truncateLen(ResumeSanitizer.sanitizeForExternalAi(req.getSummaryText().trim()), 500);
        } else if (req.getDraft() != null && req.getDraft().getSummaryText() != null) {
            nextSummary = truncateLen(ResumeSanitizer.sanitizeForExternalAi(req.getDraft().getSummaryText().trim()), 500);
        }
        nextDraft.setSummaryText(nextSummary);

        String nextMarkdown;
        if (req.isRebuildMarkdownFromDraft()) {
            nextMarkdown = buildStructuredMarkdownFromDraft(nextTitle, nextDraft);
        } else if (req.getStructuredMarkdown() != null) {
            nextMarkdown = truncateLen(
                    ResumeSanitizer.sanitizeForExternalAi(req.getStructuredMarkdown().trim()),
                    ResumeModels.MAX_STRUCTURED_MARKDOWN_LEN
            );
        } else {
            nextMarkdown = existing.getStructuredMarkdown() != null ? existing.getStructuredMarkdown() : "";
        }
        nextDraft.setStructuredMarkdown(nextMarkdown);

        String nextTagsJson = existing.getRoleTagsJson();
        if (req.getRoleTags() != null) {
            nextTagsJson = toJson(normalizeRoleTags(req.getRoleTags()));
        }

        SanitizeSummaryDto nextSanitizeSummary = stored != null && stored.getSanitizeSummary() != null
                ? stored.getSanitizeSummary()
                : ResumeSanitizer.sanitizeResumeWithReport(existing.getRawText()).summary();
        List<String> existingWarnings = stored != null && stored.getWarnings() != null
                ? new ArrayList<>(stored.getWarnings())
                : new ArrayList<>();

        StoredParsePayload nextPayload = StoredParsePayload.builder()
                .draft(nextDraft)
                .sanitizeSummary(nextSanitizeSummary)
                .warnings(existingWarnings)
                .build();
        String nextPayloadJson = toJson(nextPayload);

        final String finalTitle = nextTitle;
        final String finalSummary = nextSummary;
        final String finalMarkdown = nextMarkdown;
        final String finalTagsJson = nextTagsJson;
        UserResumeEntity updated = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeResumeWriteLock,
                () -> {
                    UserResumeEntity cur = requireResume(id);
                    if (!Objects.equals(existing.getUpdatedAt(), cur.getUpdatedAt())) {
                        throw new IllegalArgumentException("简历在保存期间已更新，请刷新后重新保存");
                    }
                    cur.setTitle(finalTitle);
                    cur.setSummaryText(finalSummary);
                    cur.setStructuredMarkdown(finalMarkdown);
                    cur.setRoleTagsJson(finalTagsJson);
                    cur.setParsedProfileJson(nextPayloadJson);
                    cur.setUpdatedAt(LocalDateTime.now());
                    userResumeMapper.updateById(cur);
                    return cur;
                }
        );
        log.info("已保存简历自由编辑内容: id={}, title={}, projects={}, mdLen={}",
                updated.getId(), updated.getTitle(),
                nextDraft.getProjects() != null ? nextDraft.getProjects().size() : 0,
                finalMarkdown.length());
        return buildDetailResult(updated, getCurrentProfileActiveResumeId());
    }

    /**
     * 将 AI 岗位定制 / 二次精修结果落盘为独立「岗位定制版」简历档案（不挤占 10 份母版配额）。
     */
    public ResumeDetailResult saveTailoredResume(Long parentResumeId, SaveTailoredResumeRequest req) throws IOException {
        return saveTailoredResume(parentResumeId, req, req != null && req.getTargetTrackId() != null, false);
    }

    public ResumeDetailResult saveJobSuggestion(Long parentResumeId, SaveTailoredResumeRequest req) throws IOException {
        return saveTailoredResume(parentResumeId, req, true, false);
    }

    public boolean importJobSuggestion(Long parentResumeId, SaveTailoredResumeRequest req) throws IOException {
        return saveTailoredResume(parentResumeId, req, true, true) != null;
    }

    private ResumeDetailResult saveTailoredResume(
            Long parentResumeId, SaveTailoredResumeRequest req, boolean matchJob, boolean historicalImport
    ) throws IOException {
        if (req == null) {
            throw new IllegalArgumentException("保存岗位优化建议请求不能为空");
        }
        String rawMd = req.getTailoredMarkdown() != null ? req.getTailoredMarkdown().trim() : "";
        if (rawMd.isBlank() && req.getTailorReport() != null) {
            rawMd = ResumeTailorService.buildAdviceChecklistMarkdown(req.getTailorReport());
        }
        if (rawMd.isBlank()) {
            throw new IllegalArgumentException("优化建议正文不能为空");
        }
        UserResumeEntity parent = (parentResumeId != null && parentResumeId > 0)
                ? userResumeMapper.selectById(parentResumeId)
                : null;
        String normPlatform = normalizeTailorPlatform(req.getTargetPlatform());
        Long trackId = req.getTargetTrackId();
        String jobTitle = req.getTargetJobTitle() != null ? req.getTargetJobTitle().trim() : "";
        String companyName = req.getTargetCompanyName() != null ? req.getTargetCompanyName().trim() : "";
        String defaultTitle = !companyName.isBlank() && !jobTitle.isBlank()
                ? companyName + "·" + jobTitle + "（优化建议）"
                : !jobTitle.isBlank()
                ? jobTitle + "（优化建议）"
                : (parent != null ? parent.getTitle() + "（岗位优化建议）" : "岗位优化建议");
        String cleanTitle = resolveTitle(req.getTitle(), defaultTitle);

        String sanitizedMd = truncateLen(
                ResumeSanitizer.sanitizeForExternalAi(rawMd),
                ResumeModels.MAX_STRUCTURED_MARKDOWN_LEN
        );
        String tailorReportJson = req.getTailorReport() != null ? toJson(req.getTailorReport()) : null;
        String sanitizedSummary = req.getSummaryText() != null
                ? truncateLen(ResumeSanitizer.sanitizeForExternalAi(req.getSummaryText().trim()), 500)
                : "";

        StoredParsePayload parentPayload = parent != null ? parseStoredPayload(parent.getParsedProfileJson()) : null;
        ParsedResumeDraftDto inheritedDraft = parentPayload != null && parentPayload.getDraft() != null
                ? copyDraftWithMarkdown(parentPayload.getDraft(), sanitizedMd, sanitizedSummary)
                : ParsedResumeDraftDto.builder().structuredMarkdown(sanitizedMd).summaryText(sanitizedSummary).build();

        ResumeSanitizer.SanitizeReport sanitizeReport = ResumeSanitizer.sanitizeResumeWithReport(sanitizedMd);
        StoredParsePayload payload = StoredParsePayload.builder()
                .draft(inheritedDraft)
                .sanitizeSummary(sanitizeReport.summary())
                .warnings(new ArrayList<>())
                .build();
        String payloadJson = toJson(payload);

        List<String> roleTags = req.getRoleTags() != null && !req.getRoleTags().isEmpty()
                ? normalizeRoleTags(req.getRoleTags())
                : (!jobTitle.isBlank()
                ? normalizeRoleTags(List.of(jobTitle))
                : (parent != null ? parseStringListJson(parent.getRoleTagsJson()) : new ArrayList<>()));
        byte[] mdBytes = sanitizedMd.getBytes(StandardCharsets.UTF_8);
        String sha256 = computeSha256Bytes(mdBytes);
        String fileName = cleanTitle.replaceAll("[\\\\/:*?\"<>|]", "_") + ".md";

        Long overwriteId = req.getOverwriteResumeId();
        Path storageDir = resolveStorageDir();
        Files.createDirectories(storageDir);

        UserResumeEntity saved = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeResumeWriteLock,
                () -> {
                    LocalDateTime now = LocalDateTime.now();
                    if (trackId != null && (trackId <= 0 || (jobTrackMapper != null && jobTrackMapper.selectById(trackId) == null))) {
                        if (historicalImport) return null;
                        throw new IllegalArgumentException("所选求职岗位已不存在");
                    }
                    if (historicalImport) {
                        Long jobId = req.getTargetJobId();
                        if (userResumeMapper.isTailorDismissed(normPlatform, jobId, trackId)) return null;
                        // 旧研判迁移到轨道 1。已有档案和删除记录仍由原来的无方向记录保留。
                        if (Long.valueOf(1).equals(trackId) && (userResumeMapper.isTailorDismissed(normPlatform, jobId, null)
                                || findTailoredResumeForJob(normPlatform, jobId) != null)) return null;
                    }
                    UserResumeEntity existingTailored = overwriteId != null && overwriteId > 0
                            ? userResumeMapper.selectById(overwriteId)
                            : matchJob ? findTailoredResumeForJob(normPlatform, req.getTargetJobId(), trackId) : null;
                    if (existingTailored != null && (matchJob || existingTailored.getTargetTrackId() != null)
                            && (!Objects.equals(trackId, existingTailored.getTargetTrackId())
                                || !Objects.equals(req.getTargetJobId(), existingTailored.getTargetJobId())
                                || !normPlatform.equals(normalizeTailorPlatform(existingTailored.getTargetPlatform())))) {
                        throw new IllegalArgumentException("不能覆盖其他岗位或求职方向的定制简历");
                    }
                    if (existingTailored != null) {
                        if (historicalImport) return null;
                        if (ResumeModels.KIND_TAILORED.equalsIgnoreCase(existingTailored.getResumeKind())) {
                            existingTailored.setTitle(cleanTitle);
                            existingTailored.setFileName(fileName);
                            existingTailored.setFileSize((long) mdBytes.length);
                            existingTailored.setFileSha256(sha256);
                            existingTailored.setRoleTagsJson(toJson(roleTags));
                            existingTailored.setTargetPlatform(normPlatform);
                            existingTailored.setTargetJobId(req.getTargetJobId());
                            existingTailored.setTargetJobTitle(jobTitle);
                            existingTailored.setTargetCompanyName(companyName);
                            if (parent != null) {
                                existingTailored.setParentResumeId(parent.getId());
                            }
                            if (tailorReportJson != null) {
                                existingTailored.setTailorReportJson(tailorReportJson);
                            }
                            existingTailored.setRawText(sanitizedMd);
                            existingTailored.setSanitizedText(sanitizedMd);
                            existingTailored.setStructuredMarkdown(sanitizedMd);
                            existingTailored.setSummaryText(sanitizedSummary);
                            existingTailored.setParsedProfileJson(payloadJson);
                            existingTailored.setMaskedCount(sanitizeReport.summary().getTotalMasked());
                            existingTailored.setUpdatedAt(now);
                            userResumeMapper.updateById(existingTailored);
                            try {
                                Path dst = resolveSafePath(storageDir, existingTailored.getRelativePath());
                                Files.createDirectories(dst.getParent());
                                Path staged = Files.createTempFile(dst.getParent(), "suggestion-", ".tmp");
                                try {
                                    Files.write(staged, mdBytes);
                                    moveReplacing(staged, dst);
                                } finally {
                                    Files.deleteIfExists(staged);
                                }
                            } catch (IOException e) {
                                throw new IllegalStateException("更新定制版简历文件失败：" + e.getMessage(), e);
                            }
                            return existingTailored;
                        }
                    }

                    UserResumeEntity entity = new UserResumeEntity();
                    entity.setTitle(cleanTitle);
                    entity.setFileName(fileName);
                    entity.setFileExt(ResumeModels.EXT_MD);
                    entity.setFileSize((long) mdBytes.length);
                    entity.setPageCount(1);
                    entity.setFileSha256(sha256);
                    entity.setRelativePath("pending");
                    entity.setRoleTagsJson(toJson(roleTags));
                    entity.setResumeKind(ResumeModels.KIND_TAILORED);
                    entity.setParentResumeId(parent != null ? parent.getId() : null);
                    entity.setTargetPlatform(normPlatform);
                    entity.setTargetJobId(req.getTargetJobId());
                    entity.setTargetTrackId(trackId);
                    entity.setTargetJobTitle(jobTitle);
                    entity.setTargetCompanyName(companyName);
                    entity.setTailorReportJson(tailorReportJson);
                    entity.setExtractionStatus(ResumeModels.EXTRACT_MANUAL);
                    entity.setParseMode(ResumeModels.PARSE_AI_STRUCTURED);
                    entity.setRawText(sanitizedMd);
                    entity.setSanitizedText(sanitizedMd);
                    entity.setStructuredMarkdown(sanitizedMd);
                    entity.setSummaryText(sanitizedSummary);
                    entity.setParsedProfileJson(payloadJson);
                    entity.setMaskedCount(sanitizeReport.summary().getTotalMasked());
                    entity.setIsActive(0);
                    entity.setCreatedAt(now);
                    entity.setUpdatedAt(now);
                    userResumeMapper.insert(entity);

                    String relPath = entity.getId() + "/source.md";
                    try {
                        Path dst = resolveSafePath(storageDir, relPath);
                        Files.createDirectories(dst.getParent());
                        Files.write(dst, mdBytes);
                    } catch (IOException e) {
                        throw new IllegalStateException("写入定制版简历文件失败：" + e.getMessage(), e);
                    }
                    UserResumeEntity patch = new UserResumeEntity();
                    patch.setId(entity.getId());
                    patch.setRelativePath(relPath);
                    userResumeMapper.updateById(patch);
                    entity.setRelativePath(relPath);
                    return entity;
                }
        );

        if (saved == null) return null;
        if (req.isAutoRenderImage()) {
            try {
                renderMarkdownToBossImage(saved.getId());
                saved = requireResume(saved.getId());
            } catch (Exception e) {
                log.warn("定制版简历自动渲染图片失败 (id={}): {}", saved.getId(), e.getMessage());
            }
        }
        log.info("已保存岗位定制版简历: id={}, parentId={}, platform={}, jobId={}, title={}",
                saved.getId(), parent != null ? parent.getId() : null, normPlatform, req.getTargetJobId(), saved.getTitle());
        return buildDetailResult(saved, getCurrentProfileActiveResumeId());
    }

    /**
     * 将当前简历版本的 Markdown 正文直接渲染为高清排版长图并保存为该版本专属 Boss 图片简历。
     */
    public SyncBossImageResult renderMarkdownToBossImage(Long id) throws IOException {
        UserResumeEntity entity = requireResume(id);
        String markdown = entity.getStructuredMarkdown() != null && !entity.getStructuredMarkdown().isBlank()
                ? entity.getStructuredMarkdown()
                : (entity.getSanitizedText() != null ? entity.getSanitizedText() : "");
        if (markdown.isBlank()) {
            throw new IllegalArgumentException("当前简历没有可渲染的正文内容，请先填写或识别简历正文");
        }

        BufferedImage rendered = renderMarkdownToImage(entity.getTitle(), markdown);
        String chosenFormat = "png";
        byte[] encoded = encodeImage(rendered, "png", 1.0f);
        if (encoded.length > PNG_SWITCH_THRESHOLD_BYTES) {
            chosenFormat = "jpg";
            encoded = encodeImage(rendered, "jpg", 0.90f);
        }
        if (encoded.length > BossResumeImageService.MAX_FILE_SIZE) {
            encoded = encodeImage(rendered, "jpg", 0.78f);
        }

        Path storageDir = resolveStorageDir();
        Path resumeDir = resolveSafePath(storageDir, String.valueOf(entity.getId()));
        Files.createDirectories(resumeDir);
        Path tempImg = Files.createTempFile(resumeDir, "md-render-", ".tmp");
        UserResumeEntity updatedEntity;
        try {
            Files.write(tempImg, encoded);
            updatedEntity = replaceResumeImage(id, tempImg, chosenFormat);
        } finally {
            Files.deleteIfExists(tempImg);
        }

        Map<String, Object> metadata = Map.of(
                "exists", true,
                "fileName", "image." + chosenFormat,
                "size", encoded.length,
                "previewUrl", "/api/resumes/" + id + "/image"
        );
        ResumeSummaryDto summary = toSummaryDto(updatedEntity, getCurrentProfileActiveResumeId());
        log.info("已将 Markdown 正文渲染生成专属图片简历: resumeId={}, size={}x{}, format={}, bytes={}",
                id, rendered.getWidth(), rendered.getHeight(), chosenFormat, encoded.length);
        return new SyncBossImageResult(
                summary,
                metadata,
                1,
                1,
                rendered.getWidth(),
                rendered.getHeight(),
                chosenFormat,
                encoded.length,
                Collections.emptyList()
        );
    }

    /**
     * 将结构化画像与项目块一键重排为清晰规范的脱敏 Markdown 正文。
     */
    public static String buildStructuredMarkdownFromDraft(String title, ParsedResumeDraftDto draft) {
        StringBuilder sb = new StringBuilder();
        String heading = title != null && !title.isBlank() ? title.trim() : "个人简历";
        sb.append("# ").append(heading).append("\n\n");

        List<String> metaParts = new ArrayList<>();
        if (draft.getUserDegree() != null && !draft.getUserDegree().isBlank()) {
            metaParts.add("学历：" + draft.getUserDegree());
        }
        if (draft.getYearsOfExperience() != null) {
            metaParts.add("经验：" + draft.getYearsOfExperience() + " 年");
        }
        if (draft.getHomeCity() != null && !draft.getHomeCity().isBlank()) {
            metaParts.add("城市：" + draft.getHomeCity());
        }
        if (draft.getExpectedSalaryMinK() != null || draft.getExpectedSalaryMaxK() != null) {
            String minS = draft.getExpectedSalaryMinK() != null ? draft.getExpectedSalaryMinK() + "K" : "";
            String maxS = draft.getExpectedSalaryMaxK() != null ? draft.getExpectedSalaryMaxK() + "K" : "";
            metaParts.add("期望薪资：" + minS + (minS.isEmpty() || maxS.isEmpty() ? "" : "-") + maxS);
        }
        if (!metaParts.isEmpty()) {
            sb.append("> ").append(String.join(" | ", metaParts)).append("\n\n");
        }

        if (draft.getSummaryText() != null && !draft.getSummaryText().isBlank()) {
            sb.append("## 个人概要\n").append(draft.getSummaryText().trim()).append("\n\n");
        }

        boolean hasCore = draft.getCoreSkills() != null && !draft.getCoreSkills().isEmpty();
        boolean hasBonus = draft.getBonusSkills() != null && !draft.getBonusSkills().isEmpty();
        if (hasCore || hasBonus) {
            sb.append("## 核心技能\n");
            if (hasCore) {
                sb.append("- **核心技能**：").append(String.join("、", draft.getCoreSkills())).append("\n");
            }
            if (hasBonus) {
                sb.append("- **加分技能**：").append(String.join("、", draft.getBonusSkills())).append("\n");
            }
            sb.append("\n");
        }

        if (draft.getProjects() != null && !draft.getProjects().isEmpty()) {
            sb.append("## 核心项目与工作经历\n");
            for (ParsedResumeProjectDto p : draft.getProjects()) {
                if (p == null) continue;
                String name = p.getName() != null ? p.getName().trim() : "";
                if (name.isEmpty()) continue;
                sb.append("### ").append(name);
                List<String> sub = new ArrayList<>();
                if (p.getRole() != null && !p.getRole().isBlank()) sub.add(p.getRole().trim());
                if (p.getPeriod() != null && !p.getPeriod().isBlank()) sub.add(p.getPeriod().trim());
                if (!sub.isEmpty()) {
                    sb.append("（").append(String.join(" · ", sub)).append("）");
                }
                sb.append("\n");
                if (p.getTechStack() != null && !p.getTechStack().isEmpty()) {
                    sb.append("- **关键词**：").append(String.join("、", p.getTechStack())).append("\n");
                }
                if (p.getHighlights() != null) {
                    for (String hl : p.getHighlights()) {
                        if (hl != null && !hl.isBlank()) {
                            sb.append("- ").append(hl.trim()).append("\n");
                        }
                    }
                }
                sb.append("\n");
            }
        }
        return truncateLen(ResumeSanitizer.sanitizeForExternalAi(sb.toString().trim()), ResumeModels.MAX_STRUCTURED_MARKDOWN_LEN);
    }

    public Long getCurrentProfileActiveResumeId() {
        if (profileMapper == null) {
            return null;
        }
        UserPreferenceProfileEntity profile = profileMapper.selectOne(
                new QueryWrapper<UserPreferenceProfileEntity>()
                        .eq("is_active", 1)
                        .orderByDesc("updated_at")
                        .last("LIMIT 1")
        );
        return profile != null ? profile.getActiveResumeId() : null;
    }

    /**
     * 获取当前求职偏好已关联的简历轻量摘要（供 GET /api/scoring/profile 附带返回）。
     */
    public ResumeSummaryDto getActiveResumeSummary(Long activeResumeId) {
        if (activeResumeId == null) {
            return null;
        }
        UserResumeEntity entity = userResumeMapper.selectById(activeResumeId);
        if (entity == null) {
            return null;
        }
        return toSummaryDto(entity, activeResumeId);
    }

    /**
     * 查询单份简历详情（含脱敏正文、分项脱敏统计、结构化草稿）。
     */
    public ResumeDetailResult getResumeDetail(Long id) {
        UserResumeEntity entity = requireResume(id);
        return buildDetailResult(entity, getCurrentProfileActiveResumeId());
    }

    /**
     * 使用当前 AI 配置或本地规则重新解析已有简历原件（严禁修改 user_preference_profile）。
     */
    public UploadResumeResult reparseResume(Long id, boolean useAi) {
        UserResumeEntity existing = requireResume(id);
        String rawText = existing.getRawText() != null ? existing.getRawText() : "";
        int effectiveChars = ResumeDocumentExtractor.countEffectiveChars(rawText);
        boolean pdf = ResumeModels.EXT_PDF.equals(existing.getFileExt());
        if (rawText.isBlank() || (pdf && effectiveChars < ResumeDocumentExtractor.MIN_USABLE_PDF_CHARS)) {
            throw new IllegalArgumentException("原件没有足够的文字可重新识别，已保留当前编辑内容");
        }

        ResumeSanitizer.SanitizeReport sanitizeReport = ResumeSanitizer.sanitizeResumeWithReport(rawText);
        var parseResult = parserService.parse(sanitizeReport.sanitizedText(), useAi);
        ParsedResumeDraftDto draft = parseResult.draft();
        List<String> warnings = new ArrayList<>(parseResult.warnings());
        if (pdf && effectiveChars < ResumeDocumentExtractor.MIN_EFFECTIVE_CHARS_FOR_TEXT_PDF) {
            warnings.add("PDF 提取到的文字较少，请核对识别结果是否完整");
        }
        if (ResumeModels.PARSE_LOCAL_RULE.equals(parseResult.parseMode())
                && (draft.getProjects() == null || draft.getProjects().isEmpty())) {
            var existingProjects = extractStructuredProjects(existing);
            if (!existingProjects.isEmpty()) {
                draft.setProjects(existingProjects);
                warnings.add("本地规则未提取到项目，已保留原有项目");
            }
        }

        StoredParsePayload payload = StoredParsePayload.builder()
                .draft(draft)
                .sanitizeSummary(sanitizeReport.summary())
                .warnings(warnings)
                .build();
        String payloadJson = toJson(payload);

        UserResumeEntity updated = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeResumeWriteLock,
                () -> {
                    UserResumeEntity current = requireResume(id);
                    if (!Objects.equals(existing.getUpdatedAt(), current.getUpdatedAt())) {
                        throw new IllegalArgumentException("识别期间简历已更新，已保留最新编辑。请刷新后再试");
                    }
                    LocalDateTime now = LocalDateTime.now();
                    current.setParseMode(parseResult.parseMode());
                    current.setModelUsed(parseResult.modelUsed());
                    if (pdf && ResumeModels.EXTRACT_SCANNED_IMAGE_ONLY.equals(current.getExtractionStatus())) {
                        current.setExtractionStatus(ResumeModels.EXTRACT_OK);
                    }
                    current.setSanitizedText(sanitizeReport.sanitizedText());
                    current.setStructuredMarkdown(draft.getStructuredMarkdown());
                    current.setSummaryText(draft.getSummaryText());
                    current.setParsedProfileJson(payloadJson);
                    current.setMaskedCount(sanitizeReport.summary().getTotalMasked());
                    current.setUpdatedAt(now);
                    userResumeMapper.updateById(current);
                    return current;
                }
        );

        Long activeResumeId = getCurrentProfileActiveResumeId();
        return new UploadResumeResult(
                toSummaryDto(updated, activeResumeId),
                null,
                false,
                updated.getExtractionStatus(),
                updated.getParseMode(),
                sanitizeReport.summary(),
                draft,
                sanitizeReport.sanitizedText(),
                warnings,
                parseResult.aiFailed()
        );
    }

    /**
     * 删除简历记录及磁盘原件目录；若正被 active_resume_id 引用则仅置空该引用，严禁清空用户已保存的 resume_text。
     */
    public DeleteResumeResult deleteResume(Long id) {
        UserResumeEntity deleted = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeResumeWriteLock,
                () -> {
                    UserResumeEntity entity = requireResume(id);
                    if (ResumeModels.KIND_TAILORED.equalsIgnoreCase(entity.getResumeKind())
                            && entity.getTargetJobId() != null && entity.getTargetJobId() > 0) {
                        userResumeMapper.dismissTailor(normalizeTailorPlatform(entity.getTargetPlatform()),
                                entity.getTargetJobId(), entity.getTargetTrackId());
                    }
                    userResumeMapper.deleteById(id);
                    if (profileMapper != null) {
                        // 显式只将 active_resume_id 置 NULL，绝不修改 resume_text、profile_input_hash 或其他偏好字段
                        profileMapper.update(null, new UpdateWrapper<UserPreferenceProfileEntity>()
                                .eq("active_resume_id", id)
                                .set("active_resume_id", null));
                    }
                    if (bossConfigMapper != null) {
                        bossConfigMapper.update(null, new UpdateWrapper<BossConfigEntity>()
                                .eq("default_resume_id", id)
                                .set("default_resume_id", null));
                    }
                    if (jobTrackMapper != null) {
                        jobTrackMapper.update(null, new UpdateWrapper<com.zeqi.application.scoring.entity.JobTrackEntity>()
                                .eq("resume_id", id)
                                .set("resume_id", null));
                    }
                    return entity;
                }
        );

        deleteResumeDirectoryQuietly(deleted.getId());
        Long remainingActiveId = getCurrentProfileActiveResumeId();
        log.info("已删除本地简历档案及原件目录: id={}, fileName={}", deleted.getId(), deleted.getFileName());
        return new DeleteResumeResult(deleted.getId(), remainingActiveId);
    }

    /**
     * 解析可读的本地简历原件路径供预览/下载接口流式返回。
     */
    public ResumeFileInfo resolveReadableFile(Long id) throws IOException {
        UserResumeEntity entity = requireResume(id);
        Path storageDir = resolveStorageDir();
        Path filePath = resolveSafePath(storageDir, entity.getRelativePath());
        if (!Files.isRegularFile(filePath) || !Files.isReadable(filePath)) {
            throw new NoSuchElementException("本地简历原件文件不存在或已被移走");
        }
        String contentType = resolveContentType(entity.getFileExt());
        return new ResumeFileInfo(filePath, entity.getFileName(), contentType, Files.size(filePath));
    }

    /**
     * R2：重命名简历版本显示名。
     */
    public ResumeSummaryDto renameResume(Long id, String newTitle) {
        return updateResumeMetadata(id, newTitle, null, null);
    }

    /**
     * 更新简历档案包的元数据：标题、该版本专属打招呼精炼简介、主攻方向标签（传 null 表示保持原值）。
     */
    public ResumeSummaryDto updateResumeMetadata(
            Long id,
            String newTitle,
            String newSummaryText,
            List<String> newRoleTags
    ) {
        final String cleanedTitle;
        if (newTitle != null) {
            String t = CONTROL_CHARS.matcher(newTitle).replaceAll("").trim();
            if (t.isEmpty()) {
                throw new IllegalArgumentException("简历版本名称不能为空");
            }
            cleanedTitle = t.length() > 60 ? t.substring(0, 60).trim() : t;
        } else {
            cleanedTitle = null;
        }

        final String cleanedSummary;
        if (newSummaryText != null) {
            String s = ResumeSanitizer.sanitizeForExternalAi(newSummaryText.trim());
            cleanedSummary = s.length() > 500 ? s.substring(0, 500).trim() : s;
        } else {
            cleanedSummary = null;
        }

        final String cleanedTagsJson;
        if (newRoleTags != null) {
            Set<String> dedup = new LinkedHashSet<>();
            for (String tag : newRoleTags) {
                if (tag == null) continue;
                String t = CONTROL_CHARS.matcher(tag).replaceAll("").trim();
                if (!t.isEmpty() && dedup.size() < 8) {
                    dedup.add(t.length() <= 24 ? t : t.substring(0, 24));
                }
            }
            cleanedTagsJson = toJson(new ArrayList<>(dedup));
        } else {
            cleanedTagsJson = null;
        }

        UserResumeEntity updated = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeResumeWriteLock,
                () -> {
                    UserResumeEntity entity = requireResume(id);
                    if (cleanedTitle != null) entity.setTitle(cleanedTitle);
                    if (cleanedSummary != null) {
                        entity.setSummaryText(cleanedSummary);
                        StoredParsePayload payload = parseStoredPayload(entity.getParsedProfileJson());
                        if (payload != null && payload.getDraft() != null) {
                            payload.getDraft().setSummaryText(cleanedSummary);
                            entity.setParsedProfileJson(toJson(payload));
                        }
                    }
                    if (cleanedTagsJson != null) entity.setRoleTagsJson(cleanedTagsJson);
                    entity.setUpdatedAt(LocalDateTime.now());
                    userResumeMapper.updateById(entity);
                    return entity;
                }
        );
        return toSummaryDto(updated, getCurrentProfileActiveResumeId());
    }

    /**
     * 为指定简历版本单独上传或替换专属图片简历（存储于 {resumeId}/image.{ext}，彻底解耦单图限制）。
     */
    public ResumeSummaryDto uploadResumeImage(Long id, MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的图片简历");
        }
        if (file.getSize() > BossResumeImageService.MAX_FILE_SIZE) {
            throw new IllegalArgumentException("图片大小不能超过 10MB");
        }
        UserResumeEntity existing = requireResume(id);
        Path storageDir = resolveStorageDir();
        Path resumeDir = resolveSafePath(storageDir, String.valueOf(existing.getId()));
        Files.createDirectories(resumeDir);
        Path tempFile = Files.createTempFile(resumeDir, "img-upload-", ".tmp");
        try {
            file.transferTo(tempFile);
            if (Files.size(tempFile) > BossResumeImageService.MAX_FILE_SIZE) {
                throw new IllegalArgumentException("图片大小不能超过 10MB");
            }
            String ext = detectValidatedImageExtension(tempFile);
            UserResumeEntity updated = replaceResumeImage(id, tempFile, ext);
            log.info("已为简历档案上传专属图片简历: resumeId={}", id);
            return toSummaryDto(updated, getCurrentProfileActiveResumeId());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    /** 删除配套图片。仍与原件共用路径的旧版纯图档案可先替换附件。 */
    public ResumeSummaryDto deleteResumeImage(Long id) throws IOException {
        ScoringWriteLock.LOCK.lock();
        try {
            UserResumeEntity existing = requireResume(id);
            Path original = resolveSafePath(resolveStorageDir(), existing.getRelativePath());
            Path oldImage = resolveResumeImagePath(existing).orElse(null);
            if (original.equals(oldImage)) {
                throw new IllegalArgumentException("该旧版图片附件与原件共用文件，请先替换附件");
            }
            UserResumeEntity updated = ScoringWriteLock.executeInWriteTransaction(
                    transactionManager, this::primeResumeWriteLock, () -> {
                        LocalDateTime now = LocalDateTime.now();
                        userResumeMapper.update(null, new UpdateWrapper<UserResumeEntity>()
                                .eq("id", id).set("image_relative_path", null).set("updated_at", now));
                        existing.setImageRelativePath(null);
                        existing.setUpdatedAt(now);
                        return existing;
                    });
            deletePreviousImage(oldImage, original, null);
            return toSummaryDto(updated, getCurrentProfileActiveResumeId());
        } finally {
            ScoringWriteLock.LOCK.unlock();
        }
    }

    /**
     * 读取指定简历版本的专属图片简历文件流供前端预览。
     */
    public ResumeFileInfo resolveReadableImage(Long id) throws IOException {
        UserResumeEntity entity = requireResume(id);
        Path imgPath = resolveResumeImagePath(entity)
                .orElseThrow(() -> new NoSuchElementException("该简历版本尚未配置图片简历"));
        String name = imgPath.getFileName().toString();
        String ext = extractLowerExtension(name);
        String contentType = switch (ext) {
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            default -> "image/jpeg";
        };
        return new ResumeFileInfo(imgPath, name, contentType, Files.size(imgPath));
    }

    public Optional<Path> resolveResumeImagePath(UserResumeEntity entity) {
        if (entity == null || entity.getImageRelativePath() == null || entity.getImageRelativePath().isBlank()) {
            return Optional.empty();
        }
        try {
            Path p = resolveSafePath(resolveStorageDir(), entity.getImageRelativePath());
            if (Files.isRegularFile(p) && Files.isReadable(p)) {
                return Optional.of(p);
            }
        } catch (Exception ignore) {
        }
        return Optional.empty();
    }

    public List<ParsedResumeProjectDto> extractStructuredProjects(UserResumeEntity entity) {
        if (entity == null) return Collections.emptyList();
        StoredParsePayload payload = parseStoredPayload(entity.getParsedProfileJson());
        if (payload != null && payload.getDraft() != null && payload.getDraft().getProjects() != null) {
            return payload.getDraft().getProjects();
        }
        return Collections.emptyList();
    }

    /**
     * R2：切换当前活跃简历版本（仅更新 is_active 与 active_resume_id，绝不静默覆盖 resume_text 或改变 profile_input_hash）。
     */
    public ResumeDetailResult activateResume(Long id) {
        UserResumeEntity activated = ScoringWriteLock.executeInWriteTransaction(
                transactionManager,
                this::primeResumeWriteLock,
                () -> {
                    UserResumeEntity entity = requireResume(id);
                    userResumeMapper.update(null, new UpdateWrapper<UserResumeEntity>()
                            .ne("id", id)
                            .eq("is_active", 1)
                            .set("is_active", 0));
                    entity.setIsActive(1);
                    userResumeMapper.update(null, new UpdateWrapper<UserResumeEntity>()
                            .eq("id", id).set("is_active", 1));

                    if (profileMapper != null) {
                        UserPreferenceProfileEntity activeProfile = profileMapper.selectOne(
                                new QueryWrapper<UserPreferenceProfileEntity>()
                                        .eq("is_active", 1)
                                        .orderByDesc("id")
                                        .last("LIMIT 1")
                        );
                        if (activeProfile != null) {
                            profileMapper.update(null, new UpdateWrapper<UserPreferenceProfileEntity>()
                                    .eq("id", activeProfile.getId())
                                    .set("active_resume_id", id));
                        }
                    }
                    return entity;
                }
        );
        log.info("已切换当前活跃简历版本: id={}, title={}", activated.getId(), activated.getTitle());
        return buildDetailResult(activated, activated.getId());
    }

    /**
     * R2：将本地 PDF 简历一键渲染为高清长图并写入当前简历版本专属图片简历（同时兼容同步 BossResumeImageService）。
     */
    public SyncBossImageResult syncPdfToBossImage(Long id, Integer requestedMaxPages) throws IOException {
        UserResumeEntity entity = requireResume(id);
        if (!ResumeModels.EXT_PDF.equalsIgnoreCase(entity.getFileExt())) {
            throw new IllegalArgumentException("仅 PDF 简历支持一键渲染为 Boss 图片简历；请先将 Word/Markdown 导出为 PDF 后上传");
        }
        Path pdfPath = resolveSafePath(resolveStorageDir(), entity.getRelativePath());
        if (!Files.isRegularFile(pdfPath) || !Files.isReadable(pdfPath)) {
            throw new NoSuchElementException("本地 PDF 原件不存在或无法读取");
        }

        int maxPages = requestedMaxPages == null
                ? DEFAULT_RENDER_MAX_PAGES
                : Math.max(1, Math.min(DEFAULT_RENDER_MAX_PAGES, requestedMaxPages));

        List<BufferedImage> renderedList = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int totalPages;
        try (PDDocument doc = Loader.loadPDF(pdfPath.toFile())) {
            totalPages = doc.getNumberOfPages();
            if (totalPages <= 0) {
                throw new IllegalArgumentException("该 PDF 不包含可渲染页面");
            }
            int pagesToRender = Math.min(totalPages, maxPages);
            if (totalPages > pagesToRender) {
                warnings.add("简历共 " + totalPages + " 页，为保证 Boss 聊天清晰度已选取前 " + pagesToRender + " 页拼接");
            }
            PDFRenderer renderer = new PDFRenderer(doc);
            for (int pageIndex = 0; pageIndex < pagesToRender; pageIndex++) {
                renderedList.add(renderer.renderImageWithDPI(pageIndex, PDF_RENDER_DPI, ImageType.RGB));
            }
        }

        BufferedImage stitched = stitchPagesVertically(renderedList, PRIMARY_MAX_WIDTH_PX, PAGE_DIVIDER_PX);
        String chosenFormat = "png";
        byte[] encoded = encodeImage(stitched, "png", 1.0f);
        if (encoded.length > PNG_SWITCH_THRESHOLD_BYTES) {
            chosenFormat = "jpg";
            encoded = encodeImage(stitched, "jpg", 0.88f);
        }
        if (encoded.length > JPEG_DOWNSCALE_THRESHOLD_BYTES) {
            stitched = stitchPagesVertically(renderedList, FALLBACK_MAX_WIDTH_PX, PAGE_DIVIDER_PX);
            chosenFormat = "jpg";
            encoded = encodeImage(stitched, "jpg", 0.85f);
        }
        if (encoded.length > BossResumeImageService.MAX_FILE_SIZE) {
            encoded = encodeImage(stitched, "jpg", 0.72f);
        }

        // 1. 写入当前简历版本专属目录 {resumeId}/image.{format} 并落库 image_relative_path
        Path storageDir = resolveStorageDir();
        Path resumeDir = resolveSafePath(storageDir, String.valueOf(entity.getId()));
        Files.createDirectories(resumeDir);
        Path tempImg = Files.createTempFile(resumeDir, "render-", ".tmp");
        UserResumeEntity updatedEntity;
        try {
            Files.write(tempImg, encoded);
            updatedEntity = replaceResumeImage(id, tempImg, chosenFormat);
        } finally {
            Files.deleteIfExists(tempImg);
        }

        // 2. 向后兼容同步写入旧版 BossResumeImageService（若注入）
        Map<String, Object> metadata;
        if (bossResumeImageService != null) {
            bossResumeImageService.saveRenderedImage(encoded, chosenFormat);
            metadata = bossResumeImageService.getMetadata();
        } else {
            metadata = Map.of(
                    "exists", true,
                    "fileName", "image." + chosenFormat,
                    "size", encoded.length,
                    "previewUrl", "/api/resumes/" + id + "/image"
            );
        }

        ResumeSummaryDto summary = toSummaryDto(updatedEntity, getCurrentProfileActiveResumeId());
        log.info("已将本地 PDF 简历渲染生成专属图片简历并同步: resumeId={}, pages={}/{}, size={}x{}, format={}, bytes={}",
                id, renderedList.size(), totalPages, stitched.getWidth(), stitched.getHeight(), chosenFormat, encoded.length);
        return new SyncBossImageResult(
                summary,
                metadata,
                renderedList.size(),
                totalPages,
                stitched.getWidth(),
                stitched.getHeight(),
                chosenFormat,
                encoded.length,
                warnings
        );
    }

    /**
     * R3：读取当前关联简历版本的结构化项目块，供 Stage 3「一岗一策简历微调」精准锚定真实项目。
     */
    public ActiveResumeStructuredContext getActiveResumeStructuredContext(Long activeResumeId) {
        UserResumeEntity entity = null;
        if (activeResumeId != null && activeResumeId > 0) {
            entity = userResumeMapper.selectById(activeResumeId);
        }
        if (entity == null) {
            entity = userResumeMapper.selectOne(
                    new QueryWrapper<UserResumeEntity>()
                            .eq("is_active", 1)
                            .orderByDesc("updated_at", "id")
                            .last("LIMIT 1")
            );
        }
        if (entity == null) {
            return null;
        }
        StoredParsePayload payload = parseStoredPayload(entity.getParsedProfileJson());
        List<ParsedResumeProjectDto> projects = (payload != null
                && payload.getDraft() != null
                && payload.getDraft().getProjects() != null)
                ? payload.getDraft().getProjects()
                : Collections.emptyList();
        return new ActiveResumeStructuredContext(entity.getId(), entity.getTitle(), entity.getUpdatedAt(), projects);
    }

    record AiResumeSource(Long id, String title, String kind, String text, String fileHash,
                          LocalDateTime updatedAt, ParsedResumeDraftDto draft) {}

    AiResumeSource readAiResumeSource(Long resumeId) {
        if (resumeId == null || resumeId <= 0) return null;
        UserResumeEntity entity = userResumeMapper.selectById(resumeId);
        if (entity == null) return null;
        StoredParsePayload payload = parseStoredPayload(entity.getParsedProfileJson());
        String text = entity.getStructuredMarkdown() != null && !entity.getStructuredMarkdown().isBlank()
                ? entity.getStructuredMarkdown() : entity.getSanitizedText();
        return new AiResumeSource(entity.getId(), entity.getTitle(), entity.getResumeKind(), text,
                entity.getFileSha256(), entity.getUpdatedAt(), payload != null ? payload.getDraft() : null);
    }

    boolean matchesResumeVersion(Long resumeId, LocalDateTime updatedAt) {
        if (resumeId == null) return true;
        UserResumeEntity current = userResumeMapper.selectById(resumeId);
        return current != null && updatedAt != null && updatedAt.equals(current.getUpdatedAt());
    }

    static BufferedImage stitchPagesVertically(List<BufferedImage> pages, int maxWidthPx, int dividerPx) {
        List<BufferedImage> scaled = new ArrayList<>(pages.size());
        int canvasWidth = 1;
        int totalHeight = 0;
        for (int i = 0; i < pages.size(); i++) {
            BufferedImage src = pages.get(i);
            BufferedImage pageImg = src;
            if (src.getWidth() > maxWidthPx) {
                int targetW = maxWidthPx;
                int targetH = Math.max(1, (int) Math.round(src.getHeight() * (targetW / (double) src.getWidth())));
                BufferedImage resized = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = resized.createGraphics();
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, targetW, targetH);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.drawImage(src, 0, 0, targetW, targetH, null);
                g.dispose();
                pageImg = resized;
            }
            scaled.add(pageImg);
            canvasWidth = Math.max(canvasWidth, pageImg.getWidth());
            totalHeight += pageImg.getHeight();
            if (i < pages.size() - 1) {
                totalHeight += dividerPx;
            }
        }

        BufferedImage canvas = new BufferedImage(canvasWidth, Math.max(1, totalHeight), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, canvas.getWidth(), canvas.getHeight());
        Color dividerColor = new Color(0xE2, 0xE8, 0xF0);

        int y = 0;
        for (int i = 0; i < scaled.size(); i++) {
            BufferedImage img = scaled.get(i);
            int x = (canvasWidth - img.getWidth()) / 2;
            g.drawImage(img, x, y, null);
            y += img.getHeight();
            if (i < scaled.size() - 1) {
                g.setColor(dividerColor);
                g.fillRect(0, y, canvasWidth, dividerPx);
                y += dividerPx;
            }
        }
        g.dispose();
        return canvas;
    }

    private static byte[] encodeImage(BufferedImage img, String format, float quality) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if ("png".equalsIgnoreCase(format)) {
            ImageIO.write(img, "png", baos);
            return baos.toByteArray();
        }
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            ImageIO.write(img, "jpg", baos);
            return baos.toByteArray();
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return baos.toByteArray();
    }

    private UserResumeEntity requireResume(Long id) {
        if (id == null || id <= 0) {
            throw new NoSuchElementException("无效的简历档案 ID");
        }
        UserResumeEntity entity = userResumeMapper.selectById(id);
        if (entity == null) {
            throw new NoSuchElementException("未找到该简历档案（可能已被删除）");
        }
        return entity;
    }

    private UserResumeEntity findLatestBySha256(String sha256) {
        if (sha256 == null || sha256.isBlank()) {
            return null;
        }
        return userResumeMapper.selectOne(
                new QueryWrapper<UserResumeEntity>()
                        .eq("file_sha256", sha256)
                        .orderByDesc("updated_at", "id")
                        .last("LIMIT 1")
        );
    }

    private boolean hasReadableSourceFile(UserResumeEntity entity) {
        if (entity == null || entity.getRelativePath() == null || entity.getRelativePath().isBlank()) {
            return false;
        }
        try {
            Path p = resolveSafePath(resolveStorageDir(), entity.getRelativePath());
            return Files.isRegularFile(p) && Files.isReadable(p);
        } catch (Exception e) {
            return false;
        }
    }

    private ResumeDetailResult buildDetailResult(UserResumeEntity entity, Long activeProfileResumeId) {
        StoredParsePayload payload = parseStoredPayload(entity.getParsedProfileJson());
        ParsedResumeDraftDto draft = payload != null && payload.getDraft() != null
                ? payload.getDraft()
                : ParsedResumeDraftDto.builder()
                        .structuredMarkdown(entity.getStructuredMarkdown() != null ? entity.getStructuredMarkdown() : "")
                        .summaryText(entity.getSummaryText() != null ? entity.getSummaryText() : "")
                        .build();
        SanitizeSummaryDto sanitizeSummary = payload != null && payload.getSanitizeSummary() != null
                ? payload.getSanitizeSummary()
                : ResumeSanitizer.sanitizeResumeWithReport(entity.getRawText() != null ? entity.getRawText() : "").summary();
        List<String> warnings = payload != null && payload.getWarnings() != null
                ? new ArrayList<>(payload.getWarnings())
                : new ArrayList<>();
        ResumeSummaryDto summaryDto = toSummaryDto(entity, activeProfileResumeId);
        enrichTailoredJobStatus(List.of(summaryDto));
        ResumeModels.ResumeTailorWorkbenchDto tailorReport = parseTailorReport(entity.getTailorReportJson());
        if (tailorReport != null && tailorReport.getSavedResumeId() == null) {
            tailorReport.setSavedResumeId(entity.getId());
        }
        return new ResumeDetailResult(
                summaryDto,
                draft,
                entity.getSanitizedText() != null ? entity.getSanitizedText() : "",
                entity.getSummaryText() != null ? entity.getSummaryText()
                        : tailorReport != null ? Objects.toString(tailorReport.getTailoredGreeting(), "") : "",
                sanitizeSummary,
                warnings,
                tailorReport
        );
    }

    private static ResumeModels.ResumeTailorWorkbenchDto parseTailorReport(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return MAPPER.readValue(json, ResumeModels.ResumeTailorWorkbenchDto.class);
        } catch (Exception e) {
            return null;
        }
    }

    private ResumeSummaryDto toSummaryDto(UserResumeEntity entity, Long activeProfileResumeId) {
        boolean isActive = (activeProfileResumeId != null && Objects.equals(activeProfileResumeId, entity.getId()))
                || (activeProfileResumeId == null && Integer.valueOf(1).equals(entity.getIsActive()));
        Optional<Path> imgPathOpt = resolveResumeImagePath(entity);
        boolean hasImg = imgPathOpt.isPresent();
        Long imgSize = null;
        LocalDateTime imageUpdatedAt = null;
        if (hasImg) {
            try {
                imgSize = Files.size(imgPathOpt.get());
                imageUpdatedAt = LocalDateTime.ofInstant(Files.getLastModifiedTime(imgPathOpt.get()).toInstant(), ZoneId.systemDefault());
            } catch (IOException ignore) {}
        }
        List<String> roleTags = parseStringListJson(entity.getRoleTagsJson());
        List<ParsedResumeProjectDto> projects = extractStructuredProjects(entity);
        String kind = entity.getResumeKind() != null && !entity.getResumeKind().isBlank()
                ? entity.getResumeKind().trim().toUpperCase(Locale.ROOT)
                : ResumeModels.KIND_MASTER;
        boolean hasSrcFile = hasReadableSourceFile(entity);
        ResumeModels.ResumeTailorWorkbenchDto parsedReport = parseTailorReport(entity.getTailorReportJson());
        boolean hasReport = parsedReport != null;
        boolean imagePredatesSuggestion = hasReport && imageUpdatedAt != null && parsedReport.getGeneratedAt() != null
                && imageUpdatedAt.isBefore(parsedReport.getGeneratedAt());
        int rewriteCnt = parsedReport != null && parsedReport.getRewriteSuggestions() != null
                ? parsedReport.getRewriteSuggestions().size()
                : 0;
        return ResumeSummaryDto.builder()
                .id(entity.getId())
                .title(entity.getTitle())
                .fileName(entity.getFileName())
                .fileExt(entity.getFileExt())
                .fileSize(entity.getFileSize())
                .pageCount(entity.getPageCount())
                .fileSha256(entity.getFileSha256())
                .extractionStatus(entity.getExtractionStatus())
                .parseMode(entity.getParseMode())
                .modelUsed(entity.getModelUsed())
                .maskedCount(entity.getMaskedCount() != null ? entity.getMaskedCount() : 0)
                .active(isActive)
                .rawTextLength(entity.getRawText() != null ? entity.getRawText().length() : 0)
                .sanitizedTextLength(entity.getSanitizedText() != null ? entity.getSanitizedText().length() : 0)
                .structuredMarkdownLength(entity.getStructuredMarkdown() != null ? entity.getStructuredMarkdown().length() : 0)
                .fileUrl("/api/resumes/" + entity.getId() + "/file")
                .hasSourceFile(hasSrcFile)
                .hasImageResume(hasImg)
                .imageUrl(hasImg ? "/api/resumes/" + entity.getId() + "/image" : null)
                .imageSize(imgSize)
                .imagePredatesSuggestion(imagePredatesSuggestion)
                .summaryText(entity.getSummaryText())
                .roleTags(roleTags)
                .projectCount(projects.size())
                .resumeKind(kind)
                .parentResumeId(entity.getParentResumeId())
                .targetPlatform(entity.getTargetPlatform())
                .targetJobId(entity.getTargetJobId())
                .targetTrackId(entity.getTargetTrackId())
                .targetJobTitle(entity.getTargetJobTitle())
                .targetCompanyName(entity.getTargetCompanyName())
                .hasTailorReport(hasReport)
                .tailorStale(hasReport && isSavedSuggestionStale(entity, parsedReport))
                .rewriteCount(rewriteCnt)
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }

    private boolean isSavedSuggestionStale(UserResumeEntity entity, ResumeModels.ResumeTailorWorkbenchDto report) {
        if (report.getSourceResumeId() != null) {
            UserResumeEntity source = userResumeMapper.selectById(report.getSourceResumeId());
            if (source == null) return true;
            if (report.getSourceResumeUpdatedAt() != null) {
                if (!report.getSourceResumeUpdatedAt().equals(source.getUpdatedAt())) return true;
            } else if (report.getGeneratedAt() != null && source.getUpdatedAt() != null
                    && source.getUpdatedAt().isAfter(report.getGeneratedAt())) {
                return true;
            }
        }
        if (entity.getTargetJobId() == null) return false;
        BossJobDataEntity job = loadBoundJobQuietly(ScoringModels.normalizePlatform(entity.getTargetPlatform()), entity.getTargetJobId());
        return job == null || (report.getSourceJobInputHash() != null
                && !AiDeepAnalysisService.resumeTailorJobInputHash(job).equals(report.getSourceJobInputHash()));
    }

    private static List<String> normalizeRoleTags(List<String> raw) {
        if (raw == null) return new ArrayList<>();
        Set<String> dedup = new LinkedHashSet<>();
        for (String tag : raw) {
            if (tag == null) continue;
            String t = CONTROL_CHARS.matcher(tag).replaceAll("").trim();
            if (!t.isEmpty() && dedup.size() < 8) {
                dedup.add(t.length() <= 24 ? t : t.substring(0, 24));
            }
        }
        return new ArrayList<>(dedup);
    }

    private static List<String> normalizeStringTags(List<String> raw, int maxCount, int maxLen) {
        if (raw == null) return new ArrayList<>();
        Set<String> dedup = new LinkedHashSet<>();
        for (String item : raw) {
            if (item == null) continue;
            String s = ResumeSanitizer.sanitizeField(CONTROL_CHARS.matcher(item).replaceAll("").trim());
            if (!s.isEmpty() && !s.contains("[已脱敏") && dedup.size() < maxCount) {
                dedup.add(s.length() <= maxLen ? s : s.substring(0, maxLen));
            }
        }
        return new ArrayList<>(dedup);
    }

    private static ParsedResumeDraftDto normalizeUserDraft(ParsedResumeDraftDto in, String fallbackMd) {
        String degree = in.getUserDegree() != null ? in.getUserDegree().trim() : "";
        if (!ResumeParserService.ALLOWED_DEGREES.contains(degree)) {
            degree = "";
        }
        Integer years = in.getYearsOfExperience();
        if (years != null && (years < 0 || years > 50)) {
            years = Math.max(0, Math.min(50, years));
        }
        List<String> levels = new ArrayList<>();
        if (in.getSuggestedTargetLevels() != null) {
            Set<String> seen = new LinkedHashSet<>();
            for (String lv : in.getSuggestedTargetLevels()) {
                if (lv == null) continue;
                String norm = lv.trim().toUpperCase(Locale.ROOT);
                if (ResumeParserService.ALLOWED_TARGET_LEVELS.contains(norm) && seen.add(norm)) {
                    levels.add(norm);
                }
            }
        }
        List<ParsedResumeProjectDto> cleanProjects = new ArrayList<>();
        if (in.getProjects() != null) {
            for (ParsedResumeProjectDto p : in.getProjects()) {
                if (p == null || cleanProjects.size() >= 15) continue;
                String name = ResumeSanitizer.sanitizeField(p.getName()).trim();
                if (name.isEmpty()) continue;
                String period = truncateLen(ResumeSanitizer.sanitizeField(p.getPeriod()).trim(), 48);
                String role = truncateLen(ResumeSanitizer.sanitizeField(p.getRole()).trim(), 60);
                List<String> tech = normalizeStringTags(p.getTechStack(), 12, 32);
                List<String> hls = new ArrayList<>();
                if (p.getHighlights() != null) {
                    for (String hl : p.getHighlights()) {
                        if (hl == null) continue;
                        String cleanHl = ResumeSanitizer.sanitizeField(hl.trim());
                        if (!cleanHl.isEmpty() && hls.size() < 12) {
                            hls.add(truncateLen(cleanHl, 320));
                        }
                    }
                }
                cleanProjects.add(ParsedResumeProjectDto.builder()
                        .name(truncateLen(name, 80))
                        .period(period)
                        .role(role)
                        .techStack(tech)
                        .highlights(hls)
                        .build());
            }
        }
        String city = in.getHomeCity() != null ? truncateLen(in.getHomeCity().trim(), 24) : "";
        Integer minK = in.getExpectedSalaryMinK();
        Integer maxK = in.getExpectedSalaryMaxK();
        if (minK != null && minK <= 0) minK = null;
        if (maxK != null && maxK <= 0) maxK = null;
        if (minK != null && maxK != null && minK > maxK) {
            int tmp = minK;
            minK = maxK;
            maxK = tmp;
        }
        return ParsedResumeDraftDto.builder()
                .userDegree(degree)
                .yearsOfExperience(years)
                .suggestedTargetLevels(levels)
                .suggestedTargetRoles(normalizeStringTags(in.getSuggestedTargetRoles(), 10, 32))
                .coreSkills(normalizeStringTags(in.getCoreSkills(), 24, 32))
                .bonusSkills(normalizeStringTags(in.getBonusSkills(), 24, 32))
                .homeCity(city)
                .expectedSalaryMinK(minK)
                .expectedSalaryMaxK(maxK)
                .summaryText(in.getSummaryText() != null ? truncateLen(ResumeSanitizer.sanitizeForExternalAi(in.getSummaryText().trim()), 500) : "")
                .structuredMarkdown(in.getStructuredMarkdown() != null ? in.getStructuredMarkdown() : (fallbackMd != null ? fallbackMd : ""))
                .projects(cleanProjects)
                .build();
    }

    private static ParsedResumeDraftDto copyDraftWithMarkdown(ParsedResumeDraftDto src, String md, String summary) {
        return ParsedResumeDraftDto.builder()
                .userDegree(src.getUserDegree())
                .yearsOfExperience(src.getYearsOfExperience())
                .suggestedTargetLevels(src.getSuggestedTargetLevels() != null ? new ArrayList<>(src.getSuggestedTargetLevels()) : new ArrayList<>())
                .suggestedTargetRoles(src.getSuggestedTargetRoles() != null ? new ArrayList<>(src.getSuggestedTargetRoles()) : new ArrayList<>())
                .coreSkills(src.getCoreSkills() != null ? new ArrayList<>(src.getCoreSkills()) : new ArrayList<>())
                .bonusSkills(src.getBonusSkills() != null ? new ArrayList<>(src.getBonusSkills()) : new ArrayList<>())
                .homeCity(src.getHomeCity())
                .expectedSalaryMinK(src.getExpectedSalaryMinK())
                .expectedSalaryMaxK(src.getExpectedSalaryMaxK())
                .summaryText(summary)
                .structuredMarkdown(md)
                .projects(src.getProjects() != null ? new ArrayList<>(src.getProjects()) : new ArrayList<>())
                .build();
    }

    private static String truncateLen(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen).trim();
    }

    private static String computeSha256Bytes(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256 摘要算法", e);
        }
    }

    /**
     * 使用 Java2D 将 Markdown 简历渲染为高清 A4 比例长图（支持中文自动换行与简洁视觉层级）。
     */
    static BufferedImage renderMarkdownToImage(String fallbackTitle, String markdown) {
        final int width = 1120;
        final int marginX = 68;
        final int contentWidth = width - marginX * 2;
        final String fontFamily = pickCjkFontFamily();

        Font h1Font = new Font(fontFamily, Font.BOLD, 30);
        Font h2Font = new Font(fontFamily, Font.BOLD, 21);
        Font h3Font = new Font(fontFamily, Font.BOLD, 17);
        Font bodyFont = new Font(fontFamily, Font.PLAIN, 16);
        Font quoteFont = new Font(fontFamily, Font.PLAIN, 15);
        Font footerFont = new Font(fontFamily, Font.PLAIN, 12);

        String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (!normalized.startsWith("# ") && fallbackTitle != null && !fallbackTitle.isBlank()) {
            normalized = "# " + fallbackTitle.trim() + "\n\n" + normalized;
        }
        String[] rawLines = normalized.split("\n");

        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        Graphics2D pg = probe.createGraphics();
        pg.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        record DrawOp(String kind, String text, int y, int height) {}
        List<DrawOp> ops = new ArrayList<>();
        int cursorY = 54;
        final int maxCanvasHeight = 5600;

        for (String rawLine : rawLines) {
            if (cursorY >= maxCanvasHeight - 120) {
                break;
            }
            String line = rawLine.trim();
            if (line.isEmpty()) {
                cursorY += 10;
                continue;
            }
            if (line.matches("^---+$")) {
                ops.add(new DrawOp("HR", "", cursorY + 8, 16));
                cursorY += 20;
                continue;
            }
            if (line.startsWith("# ")) {
                String text = stripInlineMd(line.substring(2).trim());
                FontMetrics fm = pg.getFontMetrics(h1Font);
                List<String> wrapped = wrapText(text, fm, contentWidth);
                for (String w : wrapped) {
                    ops.add(new DrawOp("H1", w, cursorY, 40));
                    cursorY += 40;
                }
                ops.add(new DrawOp("H1_LINE", "", cursorY + 2, 10));
                cursorY += 18;
                continue;
            }
            if (line.startsWith("## ")) {
                cursorY += 12;
                String text = stripInlineMd(line.substring(3).trim());
                FontMetrics fm = pg.getFontMetrics(h2Font);
                List<String> wrapped = wrapText(text, fm, contentWidth - 16);
                for (int i = 0; i < wrapped.size(); i++) {
                    ops.add(new DrawOp(i == 0 ? "H2_START" : "H2_CONT", wrapped.get(i), cursorY, 32));
                    cursorY += 32;
                }
                ops.add(new DrawOp("H2_LINE", "", cursorY + 2, 8));
                cursorY += 14;
                continue;
            }
            if (line.startsWith("### ")) {
                cursorY += 6;
                String text = stripInlineMd(line.substring(4).trim());
                FontMetrics fm = pg.getFontMetrics(h3Font);
                List<String> wrapped = wrapText(text, fm, contentWidth);
                for (String w : wrapped) {
                    ops.add(new DrawOp("H3", w, cursorY, 28));
                    cursorY += 28;
                }
                cursorY += 4;
                continue;
            }
            if (line.startsWith("> ")) {
                String text = stripInlineMd(line.substring(2).trim());
                FontMetrics fm = pg.getFontMetrics(quoteFont);
                List<String> wrapped = wrapText(text, fm, contentWidth - 28);
                int blockH = wrapped.size() * 25 + 16;
                ops.add(new DrawOp("QUOTE_BG", "", cursorY, blockH));
                int qy = cursorY + 8;
                for (String w : wrapped) {
                    ops.add(new DrawOp("QUOTE_TEXT", w, qy, 25));
                    qy += 25;
                }
                cursorY += blockH + 10;
                continue;
            }
            if (line.matches("^[-*•]\\s+.*")) {
                String text = stripInlineMd(line.replaceFirst("^[-*•]\\s+", "").trim());
                FontMetrics fm = pg.getFontMetrics(bodyFont);
                List<String> wrapped = wrapText(text, fm, contentWidth - 24);
                for (int i = 0; i < wrapped.size(); i++) {
                    ops.add(new DrawOp(i == 0 ? "BULLET_FIRST" : "BULLET_CONT", wrapped.get(i), cursorY, 27));
                    cursorY += 27;
                }
                cursorY += 3;
                continue;
            }
            String text = stripInlineMd(line);
            FontMetrics fm = pg.getFontMetrics(bodyFont);
            List<String> wrapped = wrapText(text, fm, contentWidth);
            for (String w : wrapped) {
                ops.add(new DrawOp("BODY", w, cursorY, 27));
                cursorY += 27;
            }
            cursorY += 5;
        }
        pg.dispose();

        int finalHeight = Math.max(760, Math.min(maxCanvasHeight, cursorY + 72));
        BufferedImage canvas = new BufferedImage(width, finalHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);

        g.setColor(Color.WHITE);
        g.fillRect(0, 0, width, finalHeight);
        // 顶部青绿装饰条
        g.setColor(new Color(0x0D, 0x94, 0x88));
        g.fillRect(0, 0, width, 10);

        Color slate900 = new Color(0x0F, 0x17, 0x2A);
        Color slate700 = new Color(0x33, 0x41, 0x55);
        Color slate500 = new Color(0x64, 0x74, 0x8B);
        Color teal700 = new Color(0x0F, 0x76, 0x6E);
        Color teal500 = new Color(0x14, 0xB8, 0xA6);
        Color divider = new Color(0xE2, 0xE8, 0xF0);
        Color quoteBg = new Color(0xF1, 0xF5, 0xF9);

        for (DrawOp op : ops) {
            switch (op.kind()) {
                case "H1" -> {
                    g.setFont(h1Font);
                    g.setColor(slate900);
                    g.drawString(op.text(), marginX, op.y() + 28);
                }
                case "H1_LINE" -> {
                    g.setColor(teal500);
                    g.fillRect(marginX, op.y(), 96, 3);
                    g.setColor(divider);
                    g.fillRect(marginX + 96, op.y() + 1, contentWidth - 96, 1);
                }
                case "H2_START" -> {
                    g.setColor(teal500);
                    g.fillRoundRect(marginX, op.y() + 5, 5, 22, 3, 3);
                    g.setFont(h2Font);
                    g.setColor(teal700);
                    g.drawString(op.text(), marginX + 14, op.y() + 23);
                }
                case "H2_CONT" -> {
                    g.setFont(h2Font);
                    g.setColor(teal700);
                    g.drawString(op.text(), marginX + 14, op.y() + 23);
                }
                case "H2_LINE" -> {
                    g.setColor(divider);
                    g.fillRect(marginX, op.y(), contentWidth, 1);
                }
                case "H3" -> {
                    g.setFont(h3Font);
                    g.setColor(slate900);
                    g.drawString(op.text(), marginX, op.y() + 20);
                }
                case "QUOTE_BG" -> {
                    g.setColor(quoteBg);
                    g.fillRoundRect(marginX, op.y(), contentWidth, op.height(), 10, 10);
                    g.setColor(teal500);
                    g.fillRect(marginX, op.y(), 4, op.height());
                }
                case "QUOTE_TEXT" -> {
                    g.setFont(quoteFont);
                    g.setColor(slate700);
                    g.drawString(op.text(), marginX + 16, op.y() + 18);
                }
                case "BULLET_FIRST" -> {
                    g.setColor(teal500);
                    g.fillOval(marginX + 5, op.y() + 11, 6, 6);
                    g.setFont(bodyFont);
                    g.setColor(slate700);
                    g.drawString(op.text(), marginX + 22, op.y() + 20);
                }
                case "BULLET_CONT" -> {
                    g.setFont(bodyFont);
                    g.setColor(slate700);
                    g.drawString(op.text(), marginX + 22, op.y() + 20);
                }
                case "HR" -> {
                    g.setColor(divider);
                    g.fillRect(marginX, op.y(), contentWidth, 1);
                }
                default -> {
                    g.setFont(bodyFont);
                    g.setColor(slate700);
                    g.drawString(op.text(), marginX, op.y() + 20);
                }
            }
        }

        // 页脚
        g.setColor(divider);
        g.fillRect(marginX, finalHeight - 44, contentWidth, 1);
        g.setFont(footerFont);
        g.setColor(slate500);
        g.drawString("择栖 ZeQi · 简历中心排版渲染", marginX, finalHeight - 22);
        g.dispose();
        return canvas;
    }

    private static String pickCjkFontFamily() {
        try {
            Set<String> available = Set.of(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()
            );
            for (String candidate : List.of(
                    "Microsoft YaHei", "Microsoft YaHei UI", "PingFang SC",
                    "Hiragino Sans GB", "Noto Sans CJK SC", "Source Han Sans SC", "SimHei"
            )) {
                if (available.contains(candidate)) {
                    return candidate;
                }
            }
        } catch (Throwable ignore) {
        }
        return Font.SANS_SERIF;
    }

    private static String stripInlineMd(String s) {
        if (s == null) return "";
        return s.replaceAll("\\*\\*([^*]+)\\*\\*", "$1")
                .replaceAll("`([^`]+)`", "$1")
                .replaceAll("\\[([^\\]]+)]\\([^)]+\\)", "$1");
    }

    private static List<String> wrapText(String text, FontMetrics fm, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return lines;
        }
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            cur.append(ch);
            if (fm.stringWidth(cur.toString()) > maxWidth && cur.length() > 1) {
                cur.deleteCharAt(cur.length() - 1);
                lines.add(cur.toString());
                cur.setLength(0);
                cur.append(ch);
            }
        }
        if (!cur.isEmpty()) {
            lines.add(cur.toString());
        }
        return lines;
    }

    private static boolean isImageExtension(String ext) {
        return "png".equals(ext) || "jpg".equals(ext) || "jpeg".equals(ext) || "gif".equals(ext);
    }

    private static String extractLowerExtension(String fileName) {
        if (fileName == null || fileName.isBlank()) return "";
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return "";
        return fileName.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
    }

    private static String detectValidatedImageExtension(Path imagePath) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(imagePath.toFile())) {
            if (input == null) {
                throw new IllegalArgumentException("无法读取图片文件");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IllegalArgumentException("文件不是有效的 PNG、JPG 或 GIF 图片");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                if (reader.getWidth(0) <= 0 || reader.getHeight(0) <= 0) {
                    throw new IllegalArgumentException("图片尺寸无效");
                }
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                return switch (format) {
                    case "png" -> "png";
                    case "jpeg", "jpg" -> "jpg";
                    case "gif" -> "gif";
                    default -> throw new IllegalArgumentException("仅支持 PNG、JPG、JPEG 和 GIF 图片");
                };
            } finally {
                reader.dispose();
            }
        }
    }

    private UserResumeEntity replaceResumeImage(Long id, Path staged, String ext) throws IOException {
        ScoringWriteLock.LOCK.lock();
        try {
            UserResumeEntity existing = requireResume(id);
            Path storage = resolveStorageDir();
            Path original = resolveSafePath(storage, existing.getRelativePath());
            Path oldImage = resolveResumeImagePath(existing).orElse(null);
            String relative = id + "/image." + ext;
            if (original.equals(resolveSafePath(storage, relative))) {
                // 同扩展名替换旧版附件时，另存一份，原路径和原件哈希仍有效。
                relative = id + "/attachment/image." + ext;
            }
            String imagePath = relative;
            Path target = resolveSafePath(storage, imagePath);
            Files.createDirectories(target.getParent());
            Path backup = target.equals(oldImage) ? Files.createTempFile(target.getParent(), "image-backup-", ".tmp") : null;
            try {
                if (backup != null) Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                moveReplacing(staged, target);
                try {
                    UserResumeEntity updated = ScoringWriteLock.executeInWriteTransaction(
                            transactionManager, this::primeResumeWriteLock, () -> {
                                UserResumeEntity current = requireResume(id);
                                current.setImageRelativePath(imagePath);
                                current.setUpdatedAt(LocalDateTime.now());
                                userResumeMapper.updateById(current);
                                return current;
                            });
                    deletePreviousImage(oldImage, original, target);
                    return updated;
                } catch (RuntimeException e) {
                    try {
                        if (backup == null) Files.deleteIfExists(target);
                        else moveReplacing(backup, target);
                    } catch (IOException restoreError) {
                        e.addSuppressed(restoreError);
                        backup = null;
                    }
                    throw e;
                }
            } finally {
                deletePreviousImage(backup, original, target);
            }
        } finally {
            ScoringWriteLock.LOCK.unlock();
        }
    }

    private static void deletePreviousImage(Path previous, Path original, Path retained) {
        if (previous == null || previous.equals(original) || previous.equals(retained)) return;
        try {
            Files.deleteIfExists(previous);
        } catch (IOException e) {
            log.warn("清理旧图片附件失败: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> parseStringListJson(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            List<Object> raw = MAPPER.readValue(json, List.class);
            List<String> out = new ArrayList<>();
            for (Object item : raw) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    out.add(String.valueOf(item).trim());
                }
            }
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static DuplicateResumeHintDto toDuplicateHint(UserResumeEntity entity) {
        return DuplicateResumeHintDto.builder()
                .id(entity.getId())
                .title(entity.getTitle())
                .fileName(entity.getFileName())
                .createdAt(entity.getCreatedAt())
                .build();
    }

    private void primeResumeWriteLock() {
        userResumeMapper.update(null, new UpdateWrapper<UserResumeEntity>()
                .setSql("masked_count = masked_count").apply("1 = 0"));
    }

    private Path resolveStorageDir() {
        return runtimeProperties.resolveResumeDir().toAbsolutePath().normalize();
    }

    private static Path resolveSafePath(Path baseDir, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("简历存储路径为空");
        }
        Path normalizedBase = baseDir.toAbsolutePath().normalize();
        Path resolved = normalizedBase.resolve(relativePath).normalize();
        if (!resolved.startsWith(normalizedBase) || resolved.equals(normalizedBase)) {
            throw new IllegalArgumentException("非法的简历存储路径");
        }
        return resolved;
    }

    private void deleteResumeDirectoryQuietly(Long resumeId) {
        if (resumeId == null || resumeId <= 0) {
            return;
        }
        try {
            Path storageDir = resolveStorageDir();
            Path dir = resolveSafePath(storageDir, String.valueOf(resumeId));
            if (!Files.exists(dir)) {
                return;
            }
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ex) {
                        log.warn("清理简历文件失败: {} ({})", path, ex.getMessage());
                    }
                });
            }
        } catch (Exception e) {
            log.warn("清理简历目录失败 (id={}): {}", resumeId, e.getMessage());
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String computeSha256(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            try (InputStream is = Files.newInputStream(file)) {
                int read;
                while ((read = is.read(buf)) != -1) {
                    md.update(buf, 0, read);
                }
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 缺少 SHA-256 摘要算法", e);
        }
    }

    private static String sanitizeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "resume";
        }
        String clean = rawName.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        if (slash >= 0) {
            clean = clean.substring(slash + 1);
        }
        clean = CONTROL_CHARS.matcher(clean).replaceAll("").trim();
        if (clean.isEmpty()) {
            return "resume";
        }
        return clean.length() <= 120 ? clean : clean.substring(0, 120);
    }

    private static String resolveTitle(String customTitle, String cleanFileName) {
        String candidate = customTitle != null && !customTitle.isBlank() ? customTitle.trim() : cleanFileName;
        if (customTitle == null || customTitle.isBlank()) {
            int dot = candidate.lastIndexOf('.');
            if (dot > 0) {
                candidate = candidate.substring(0, dot);
            }
        }
        candidate = CONTROL_CHARS.matcher(candidate).replaceAll("").trim();
        if (candidate.isEmpty()) {
            candidate = "我的简历";
        }
        return candidate.length() <= 60 ? candidate : candidate.substring(0, 60);
    }

    private static String resolveContentType(String ext) {
        if (ext == null) return "application/octet-stream";
        return switch (ext.toLowerCase(Locale.ROOT)) {
            case ResumeModels.EXT_PDF -> "application/pdf";
            case ResumeModels.EXT_DOCX -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case ResumeModels.EXT_MD -> "text/markdown; charset=UTF-8";
            case ResumeModels.EXT_TXT -> "text/plain; charset=UTF-8";
            default -> "application/octet-stream";
        };
    }

    private static String toJson(Object obj) {
        try {
            return MAPPER.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static StoredParsePayload parseStoredPayload(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, StoredParsePayload.class);
        } catch (Exception e) {
            return null;
        }
    }
}
