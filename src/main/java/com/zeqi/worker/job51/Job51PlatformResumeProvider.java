package com.zeqi.worker.job51;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.WaitUntilState;
import com.zeqi.application.scoring.dto.PlatformResumeModels;
import com.zeqi.application.scoring.dto.PlatformResumeModels.PlatformResumeFetchResult;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.PlatformResumeProvider;
import com.zeqi.application.service.PlatformRiskCooldown;
import com.zeqi.worker.manager.PlaywrightManager;
import com.zeqi.worker.utils.PlatformWebReadUtils;
import com.zeqi.worker.utils.PlatformWebReadUtils.CapturedJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 51job（前程无忧）「在线简历」只读同步实现（TODO-13）。
 * <p>
 * 优先访问现代版 https://we.51job.com/pc/my/resume（全量捕获 51job.com JSON，兼容 resultbody 封包），
 * 回退经典页 standard_resume.php，并严格拒绝页头/页脚/ICP 版权样板污染。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Job51PlatformResumeProvider implements PlatformResumeProvider {

    private static final String DOMAIN = "51job.com";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final String JOB51_MODERN_RESUME_URL = "https://we.51job.com/pc/my/resume";
    public static final String JOB51_RESUME_URL = "https://i.51job.com/resume/standard_resume.php?lang=c";

    private final PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private PlatformRiskCooldown platformRiskCooldown;

    @Override
    public boolean supportsResumeSync(String platform) {
        return ScoringModels.PLATFORM_JOB51.equals(ScoringModels.normalizePlatform(platform));
    }

    @Override
    public PlatformResumeFetchResult fetchOnlineResume(String platform) {
        if (playwrightManager == null) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                    PlatformResumeModels.STATUS_ERROR, "浏览器管理器未就绪");
        }
        String key = PlatformWebReadUtils.toManagerPlatformKey(ScoringModels.PLATFORM_JOB51);
        if (!playwrightManager.isLoggedIn(key) && !playwrightManager.hasSavedSession(key)) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                    PlatformResumeModels.STATUS_NOT_LOGGED_IN, "请先登录 51job 后再同步在线简历");
        }
        try {
            return playwrightManager.callWithReadOnlyTab(key, this::fetchJob51OnlineResumeInTab);
        } catch (Exception e) {
            log.warn("51job 只读同步在线简历失败: {}", e.getMessage());
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                    PlatformResumeModels.STATUS_ERROR, "读取 51job 在线简历失败，请确认登录状态后重试");
        }
    }

    private PlatformResumeFetchResult fetchJob51OnlineResumeInTab(Page page) {
        List<CapturedJson> capturedBodies = new CopyOnWriteArrayList<>();
        page.onRequestFinished(req -> {
            try {
                Response resp = req.response();
                if (resp != null && PlatformWebReadUtils.isResumeApiUrl(resp.url(), DOMAIN)) {
                    PlatformWebReadUtils.captureJsonBodySafe(resp, capturedBodies);
                }
            } catch (Exception ignored) {}
        });

        // 1. 优先访问现代 SPA 简历页（等待真实简历 JSON 或正文渲染完成）
        boolean modernPageLoaded = false;
        try {
            page.navigate(JOB51_MODERN_RESUME_URL, new Page.NavigateOptions()
                    .setTimeout(25_000)
                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
            modernPageLoaded = true;
            PlatformWebReadUtils.waitUntil(page, () -> pickBestResume(capturedBodies) != null
                    || isVerify(page) || isLogin(page), 9_000);
        } catch (com.microsoft.playwright.PlaywrightException e) {
            capturedBodies.clear();
            log.debug("51job 现代简历页无法打开，尝试经典页");
        }

        if (isVerify(page)) {
            if (platformRiskCooldown != null) platformRiskCooldown.recordPause(ScoringModels.PLATFORM_JOB51, Instant.now());
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                    PlatformResumeModels.STATUS_RISK_PAUSED, "读取 51job 在线简历时触发安全验证，已暂停保护账号");
        }
        if (isLogin(page)) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                    PlatformResumeModels.STATUS_NOT_LOGGED_IN, "51job 登录态已失效，请重新登录");
        }

        ParsedJob51Resume parsed = pickBestResume(capturedBodies);
        LinkedHashSet<String> attachments = new LinkedHashSet<>();
        if (parsed != null && parsed.attachments() != null) attachments.addAll(parsed.attachments());
        attachments.addAll(extractAttachmentsFromCapturedJson(capturedBodies));
        attachments.addAll(PlatformWebReadUtils.extractAttachmentNamesFromDom(page));

        String markdown = parsed != null ? parsed.markdown() : null;
        if (modernPageLoaded && (markdown == null
                || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS)) {
            markdown = PlatformWebReadUtils.extractResumeDomText(page,
                    List.of("[class*='resume-detail']", "[class*='resume-content']", "[class*='resume-box']",
                            "[class*='resume-main']", "[class*='resume']", ".resume_box", "#resume_body", "main", "#app", "#root"),
                    "51job在线简历");
        }

        // 1.5 若落地在 51job 简历中心（/resume/center），自动发现链接或只读点击「编辑简历/在线简历」卡片进入正文页
        if (modernPageLoaded && (markdown == null
                || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS)) {
            String discoveredResume = PlatformWebReadUtils.discoverNavUrl(
                    page, List.of("standard", "resume/edit", "resume/detail", "preview"), List.of("51job.com"));
            try {
                boolean enteredDetail = false;
                if (discoveredResume != null && !discoveredResume.equalsIgnoreCase(PlatformWebReadUtils.safePageUrl(page))) {
                    page.navigate(discoveredResume, new Page.NavigateOptions()
                            .setTimeout(20_000)
                            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                    enteredDetail = true;
                } else {
                    // Vue SPA 简历中心常以按钮/卡片触发路由跳转而非 <a href>，只读点开「编辑简历/预览」进入简历详情视图
                    var editBtn = page.locator("button:has-text('编辑'), a:has-text('编辑'), [class*='resume'] :text-is('编辑'), [class*='resume'] :text-is('预览')").first();
                    if (editBtn.count() > 0 && editBtn.isVisible()) {
                        editBtn.click(new com.microsoft.playwright.Locator.ClickOptions().setTimeout(4_000));
                        enteredDetail = true;
                    }
                }
                if (enteredDetail) {
                    PlatformWebReadUtils.waitUntil(page, () -> pickBestResume(capturedBodies) != null
                            || isVerify(page) || isLogin(page), 7_000);
                    if (isVerify(page)) {
                        if (platformRiskCooldown != null) platformRiskCooldown.recordPause(ScoringModels.PLATFORM_JOB51, Instant.now());
                        return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                                PlatformResumeModels.STATUS_RISK_PAUSED, "读取 51job 在线简历时触发安全验证，已暂停保护账号");
                    }
                    if (isLogin(page)) {
                        return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                                PlatformResumeModels.STATUS_NOT_LOGGED_IN, "51job 登录态已失效，请重新登录");
                    }
                    ParsedJob51Resume innerParsed = pickBestResume(capturedBodies);
                    if (innerParsed != null) {
                        parsed = innerParsed;
                        markdown = innerParsed.markdown();
                        if (innerParsed.attachments() != null) attachments.addAll(innerParsed.attachments());
                    }
                    if (markdown == null || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) {
                        markdown = PlatformWebReadUtils.extractResumeDomText(page,
                                List.of("[class*='resume-detail']", "[class*='resume-content']", "[class*='resume-box']",
                                        "[class*='resume-main']", "[class*='resume']", ".resume_box", "#resume_body", "main", "#app", "#root"),
                                "51job在线简历");
                    }
                    attachments.addAll(PlatformWebReadUtils.extractAttachmentNamesFromDom(page));
                }
            } catch (Exception ignored) {}
        }

        // 2. 回退经典页 standard_resume.php
        if (markdown == null || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) {
            try {
                capturedBodies.clear();
                page.navigate(JOB51_RESUME_URL, new Page.NavigateOptions()
                        .setTimeout(20_000)
                        .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                PlatformWebReadUtils.waitUntil(page, () -> pickBestResume(capturedBodies) != null
                        || isVerify(page) || isLogin(page), 6_000);
                if (isVerify(page)) {
                    if (platformRiskCooldown != null) platformRiskCooldown.recordPause(ScoringModels.PLATFORM_JOB51, Instant.now());
                    return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                            PlatformResumeModels.STATUS_RISK_PAUSED, "读取 51job 在线简历时触发安全验证，已暂停保护账号");
                }
                if (isLogin(page)) {
                    return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_JOB51,
                            PlatformResumeModels.STATUS_NOT_LOGGED_IN, "51job 登录态已失效，请重新登录");
                }
                ParsedJob51Resume legacyParsed = pickBestResume(capturedBodies);
                if (legacyParsed != null) {
                    parsed = legacyParsed;
                    markdown = legacyParsed.markdown();
                    if (legacyParsed.attachments() != null) attachments.addAll(legacyParsed.attachments());
                }
                if (markdown == null || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) {
                    markdown = PlatformWebReadUtils.extractResumeDomText(page,
                            List.of(".resume_box", "#resume_body", ".box_r", "[class*='resume-detail']", "main"),
                            "51job在线简历");
                }
                attachments.addAll(PlatformWebReadUtils.extractAttachmentNamesFromDom(page));
            } catch (Exception ignored) {}
        }

        if (markdown == null || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) {
            log.info("51job 在线简历正文未确认（落地页={}，捕获接口={}，附件={}）",
                    PlatformWebReadUtils.stripQueryForLog(PlatformWebReadUtils.safePageUrl(page)),
                    PlatformWebReadUtils.summarizeApiPaths(capturedBodies), attachments.size());
            String hint = attachments.isEmpty()
                    ? "未在 51job 读取到完整的在线简历正文，请先完善 51job 在线简历或直接导入本地 PDF / Word 简历"
                    : "51job 在线简历正文较空（检测到 " + attachments.size() + " 份平台附件），建议直接上传本地 PDF / Word 简历原件";
            return new PlatformResumeFetchResult(
                    ScoringModels.PLATFORM_JOB51, PlatformResumeModels.STATUS_EMPTY, hint,
                    "51job在线简历", null, PlatformResumeModels.SOURCE_ONLINE_RESUME,
                    new ArrayList<>(attachments)
            );
        }

        String title = parsed != null && parsed.title() != null && !parsed.title().isBlank()
                ? parsed.title() : "51job在线简历";
        log.info("51job 在线简历只读同步成功：title={}, chars={}, attachments={}", title, markdown.length(), attachments.size());
        return PlatformResumeFetchResult.success(
                ScoringModels.PLATFORM_JOB51,
                "已从 51job 同步在线简历",
                title,
                markdown,
                new ArrayList<>(attachments)
        );
    }

    // ==================== 纯函数静态解析（支持单测） ====================

    public record ParsedJob51Resume(String title, String markdown, List<String> attachments,
                                    String resumeId, boolean preferred, long updatedAt) {}

    private static final Comparator<ParsedJob51Resume> RESUME_PRIORITY = Comparator
            .comparing(ParsedJob51Resume::preferred)
            .thenComparing(resume -> resume.resumeId() != null)
            .thenComparingLong(ParsedJob51Resume::updatedAt)
            .thenComparingInt(resume -> PlatformWebReadUtils.countEffectiveChars(resume.markdown()))
            .thenComparing(ParsedJob51Resume::resumeId, Comparator.nullsFirst(Comparator.naturalOrder()));

    static ParsedJob51Resume pickBestResume(List<CapturedJson> bodies) {
        if (bodies == null) return null;
        return bodies.stream().map(Job51PlatformResumeProvider::parseResumeResponse)
                .filter(candidate -> candidate != null && PlatformWebReadUtils.countEffectiveChars(candidate.markdown())
                        >= PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS)
                .max(RESUME_PRIORITY).orElse(null);
    }

    public static ParsedJob51Resume parseResumeResponse(CapturedJson snapshot) {
        return PlatformWebReadUtils.isResumeApiUrl(snapshot.url(), DOMAIN) ? parseResumeJsonSnapshot(snapshot.body()) : null;
    }

    public static ParsedJob51Resume parseResumeJsonSnapshot(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            JsonNode root = MAPPER.readTree(body);
            if (!validResumeEnvelope(root)) return null;
            JsonNode unwrappedBody = Job51PlatformFeedProvider.unwrapJob51Body(root);
            if (unwrappedBody == null) return null;
            // 兼容 /open/resumes/all/profile 等接口返回多份简历数组结构
            String preferredId = PlatformWebReadUtils.firstNonBlank(
                    PlatformWebReadUtils.firstText(unwrappedBody, "defaultResumeId", "defaultProfileId"),
                    PlatformWebReadUtils.firstText(root, "defaultResumeId", "defaultProfileId"));
            if (unwrappedBody.isArray()) {
                return pickBestResumeNode(unwrappedBody, preferredId);
            }
            if (unwrappedBody.isObject()) {
                JsonNode listArr = PlatformWebReadUtils.firstArray(unwrappedBody, "resumes", "resumeList", "profiles", "list", "items");
                if (listArr != null) {
                    ParsedJob51Resume fromArr = pickBestResumeNode(listArr, preferredId);
                    if (fromArr != null) return fromArr;
                }
            }
            JsonNode data = unwrapResumeNode(unwrappedBody, 0);
            return parseSingleResumeObject(data, unwrappedBody, preferredId);
        } catch (Exception e) {
            return null;
        }
    }

    private static ParsedJob51Resume pickBestResumeNode(JsonNode arrayNode, String preferredId) {
        ParsedJob51Resume best = null;
        for (JsonNode item : arrayNode) {
            if (!item.isObject()) continue;
            ParsedJob51Resume candidate = parseSingleResumeObject(unwrapResumeNode(item, 0), item, preferredId);
            if (candidate != null && (best == null || RESUME_PRIORITY.compare(candidate, best) > 0)) {
                best = candidate;
            }
        }
        return best;
    }

    private static ParsedJob51Resume parseSingleResumeObject(JsonNode data, JsonNode metadata, String preferredId) {
        if (data == null || !data.isObject()) return null;
        try {

            JsonNode base = PlatformWebReadUtils.firstObject(data,
                    "baseInfo", "basicInfo", "userInfo", "personalInfo", "baseinfo", "userinfo");
            List<String> baseFacts = new ArrayList<>();
            if (base != null) {
                addFact(baseFacts, "学历", PlatformWebReadUtils.firstText(base, "degreeName", "education", "degree", "topDegree"));
                addFact(baseFacts, "工作年限", PlatformWebReadUtils.firstText(base, "workYearName", "workYear", "workExperience", "workyear"));
                addFact(baseFacts, "所在城市", PlatformWebReadUtils.firstText(base, "cityName", "areaName", "city", "liveArea", "currentArea"));
                addFact(baseFacts, "求职状态", PlatformWebReadUtils.firstText(base, "jobStatusName", "situation", "currentStatus"));
            }

            String advantage = PlatformWebReadUtils.firstText(data,
                    "selfEvaluation", "selfIntro", "advantage", "summary", "introduce", "selfAssessment", "comment");
            if (advantage == null && base != null) {
                advantage = PlatformWebReadUtils.firstText(base, "selfEvaluation", "advantage", "introduce");
            }

            String explicitAdvantage = PlatformWebReadUtils.firstNonBlank(
                    PlatformWebReadUtils.firstText(data, "selfEvaluation", "selfIntro", "advantage", "selfAssessment"),
                    PlatformWebReadUtils.firstText(base, "selfEvaluation", "advantage"));

            List<String> expectLines = new ArrayList<>();
            JsonNode intents = PlatformWebReadUtils.firstArray(data, "intentionList", "expectList", "jobIntentionList", "intentions");
            if (intents != null) {
                for (JsonNode it : intents) {
                    String pos = PlatformWebReadUtils.firstText(it, "positionName", "expectPosition", "funtypeName", "jobTitle", "title");
                    String city = PlatformWebReadUtils.firstText(it, "jobAreaName", "cityName", "workCity", "city");
                    String sal = PlatformWebReadUtils.firstText(it, "salaryDesc", "expectSalary", "salary");
                    String line = PlatformWebReadUtils.buildExpectLabel(pos, city, sal);
                    if (!line.isBlank()) expectLines.add("- " + line);
                }
            } else {
                JsonNode singleIntent = PlatformWebReadUtils.firstObject(data, "jobIntention", "intention", "expectInfo", "jobintent");
                if (singleIntent != null) {
                    String line = PlatformWebReadUtils.buildExpectLabel(
                            PlatformWebReadUtils.firstText(singleIntent, "positionName", "expectPosition", "funtypeName", "title"),
                            PlatformWebReadUtils.firstText(singleIntent, "jobAreaName", "cityName", "workCity"),
                            PlatformWebReadUtils.firstText(singleIntent, "salaryDesc", "expectSalary", "salary")
                    );
                    if (!line.isBlank()) expectLines.add("- " + line);
                }
            }

            List<String> skills = PlatformWebReadUtils.extractStringList(
                    PlatformWebReadUtils.firstArray(data, "skillList", "skills", "skillTags", "skill"),
                    "skillName", "name", "tagName"
            );

            List<String> workBlocks = new ArrayList<>();
            JsonNode works = PlatformWebReadUtils.firstArray(data,
                    "workList", "workExpList", "workExperiences", "workExperienceList", "work");
            if (works != null) {
                for (JsonNode w : works) {
                    String comp = PlatformWebReadUtils.firstText(w, "companyName", "company", "coname");
                    String role = PlatformWebReadUtils.firstText(w, "positionName", "jobTitle", "position", "title");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(w, "startDate", "beginDate", "startTime", "timefrom"),
                            PlatformWebReadUtils.firstText(w, "endDate", "endTime", "timeto"));
                    String desc = PlatformWebReadUtils.firstText(w, "jobDescription", "workDesc", "description", "content", "workdesc");
                    if (comp == null && role == null && desc == null) continue;
                    StringBuilder wb = new StringBuilder("### ");
                    wb.append(PlatformWebReadUtils.firstNonBlank(comp, "企业经历"));
                    if (role != null) wb.append(" · ").append(role);
                    if (!period.isBlank()) wb.append("（").append(period).append("）");
                    if (desc != null) wb.append("\n").append(desc);
                    workBlocks.add(wb.toString());
                }
            }

            List<String> projectBlocks = new ArrayList<>();
            JsonNode projects = PlatformWebReadUtils.firstArray(data,
                    "projectList", "projectExpList", "projectExperiences", "project");
            if (projects != null) {
                for (JsonNode p : projects) {
                    String name = PlatformWebReadUtils.firstText(p, "projectName", "name", "title");
                    String role = PlatformWebReadUtils.firstText(p, "role", "projectRole");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(p, "startDate", "beginDate", "startTime", "timefrom"),
                            PlatformWebReadUtils.firstText(p, "endDate", "endTime", "timeto"));
                    String desc = PlatformWebReadUtils.firstText(p, "projectDesc", "description", "responsibility", "content");
                    if (name == null && desc == null) continue;
                    StringBuilder pb = new StringBuilder("### ");
                    pb.append(PlatformWebReadUtils.firstNonBlank(name, "项目经历"));
                    if (role != null) pb.append(" · ").append(role);
                    if (!period.isBlank()) pb.append("（").append(period).append("）");
                    if (desc != null) pb.append("\n").append(desc);
                    projectBlocks.add(pb.toString());
                }
            }

            List<String> eduBlocks = new ArrayList<>();
            JsonNode edus = PlatformWebReadUtils.firstArray(data,
                    "educationList", "eduList", "eduExpList", "educationExperiences", "education");
            if (edus != null) {
                for (JsonNode e : edus) {
                    String school = PlatformWebReadUtils.firstText(e, "schoolName", "school");
                    String major = PlatformWebReadUtils.firstText(e, "majorName", "major");
                    String degree = PlatformWebReadUtils.firstText(e, "degreeName", "degree", "education");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(e, "startDate", "beginDate", "startTime", "timefrom"),
                            PlatformWebReadUtils.firstText(e, "endDate", "endTime", "timeto"));
                    String line = String.join(" · ", Arrays.asList(school, major, degree).stream()
                            .filter(s -> s != null && !s.isBlank()).toList());
                    if (!line.isBlank()) {
                        eduBlocks.add("- " + line + (!period.isBlank() ? "（" + period + "）" : ""));
                    }
                }
            }

            List<String> attachments = PlatformWebReadUtils.extractStringList(
                    PlatformWebReadUtils.firstArray(data, "attachmentList", "attachments", "attachList"),
                    "fileName", "attachName", "name", "title"
            );

            boolean hasHistory = !workBlocks.isEmpty() || !eduBlocks.isEmpty() || !projectBlocks.isEmpty();
            boolean hasProfile = !baseFacts.isEmpty() && explicitAdvantage != null;
            boolean hasContent = hasHistory || hasProfile || !expectLines.isEmpty() || !skills.isEmpty();
            if (!hasContent) return null;

            String md = PlatformWebReadUtils.buildResumeMarkdown(
                    "51job在线简历",
                    String.join("；", baseFacts),
                    advantage, expectLines, skills, workBlocks, projectBlocks, eduBlocks
            );
            String id = PlatformWebReadUtils.firstNonBlank(readResumeId(metadata), readResumeId(data));
            boolean preferred = isDefaultResume(metadata) || isDefaultResume(data) || (id != null && id.equals(preferredId));
            long updatedAt = Math.max(readResumeUpdatedAt(metadata), readResumeUpdatedAt(data));
            return new ParsedJob51Resume("51job在线简历", md, attachments, id, preferred, updatedAt);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean validResumeEnvelope(JsonNode root) {
        return PlatformWebReadUtils.validBusinessEnvelope(root, Set.of("0", "1", "200"), "status", Set.of("1", "200", "ok"), false);
    }

    private static String readResumeId(JsonNode node) {
        String id = PlatformWebReadUtils.firstText(node, "resumeId", "profileId", "resumeGuid", "resumeNo", "id");
        return "0".equals(id) ? null : id;
    }

    private static boolean isDefaultResume(JsonNode node) {
        for (String key : List.of("isDefault", "defaultFlag")) {
            JsonNode value = PlatformWebReadUtils.getFieldIgnoreCase(node, key);
            if (value != null && ("true".equalsIgnoreCase(value.asText()) || "1".equals(value.asText()))) return true;
        }
        return false;
    }

    private static long readResumeUpdatedAt(JsonNode node) {
        String value = PlatformWebReadUtils.firstText(node, "updatedAt", "updateTime", "lastUpdateTime", "modifyTime", "lastModified");
        if (value == null) return 0L;
        if (value.matches("\\d{10}|\\d{13}")) {
            long timestamp = Long.parseLong(value);
            return value.length() == 10 ? timestamp * 1000 : timestamp;
        }
        try {
            return Instant.parse(value).toEpochMilli();
        } catch (DateTimeParseException ignored) {}
        try {
            return LocalDateTime.parse(value.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (DateTimeParseException ignored) {}
        try {
            return LocalDate.parse(value).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (DateTimeParseException ignored) {
            return 0L;
        }
    }

    private static JsonNode unwrapResumeNode(JsonNode node, int depth) {
        if (node == null || !node.isObject() || depth > 4) return node;
        for (String key : List.of("resume", "resumeDetail", "resumeInfo", "detail", "data", "resultbody")) {
            JsonNode child = PlatformWebReadUtils.getFieldIgnoreCase(node, key);
            if (validResumeEnvelope(child)) {
                JsonNode unwrapped = unwrapResumeNode(child, depth + 1);
                if (unwrapped != null && hasResumeSectionKeys(unwrapped)) return unwrapped;
            }
        }
        return node;
    }

    private static boolean hasResumeSectionKeys(JsonNode n) {
        return PlatformWebReadUtils.firstArray(n,
                "workList", "workExpList", "workExperiences", "work",
                "educationList", "eduList", "eduExpList", "education",
                "projectList", "projectExpList", "projectExperiences", "project",
                "skillList", "skills", "skill") != null
                || PlatformWebReadUtils.firstText(n, "selfEvaluation", "selfIntro", "advantage") != null;
    }

    private static void addFact(List<String> out, String label, String val) {
        if (val != null && !val.isBlank()) out.add(label + "：" + val.trim());
    }

    private static List<String> extractAttachmentsFromCapturedJson(List<CapturedJson> bodies) {
        if (bodies == null || bodies.isEmpty()) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (CapturedJson capture : bodies) {
            String body = capture.body();
            if (body == null || body.isBlank()) continue;
            try {
                JsonNode root = MAPPER.readTree(body);
                if (!validResumeEnvelope(root)) continue;
                JsonNode data = Job51PlatformFeedProvider.unwrapJob51Body(root);
                if (data == null) continue;
                JsonNode arr = data.isArray() ? data : PlatformWebReadUtils.firstArray(data,
                        "attachmentList", "attachments", "attachList", "attachResumes", "resumes", "list", "items");
                if (arr == null) continue;
                for (JsonNode item : arr) {
                    if (item == null || !item.isObject()) continue;
                    String fn = PlatformWebReadUtils.firstText(item, "fileName", "attachName", "attachmentName", "resumeFileName");
                    if (fn != null && fn.matches("(?i).*\\.(pdf|docx?)$")) {
                        out.add(fn);
                    }
                }
            } catch (Exception ignored) {}
        }
        return new ArrayList<>(out);
    }

    private static String buildPeriod(String start, String end) {
        return PlatformWebReadUtils.formatResumePeriod(start, end);
    }

    private static boolean isVerify(Page page) {
        String url = PlatformWebReadUtils.safePageUrl(page);
        if (PlatformWebReadUtils.isCommonVerificationUrl(url)) return true;
        try {
            return page.locator("p.waf-nc-title:visible, #nc_1_n1z:visible, .nc-container:visible, iframe[src*='captcha']:visible").count() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isLogin(Page page) {
        String url = PlatformWebReadUtils.safePageUrl(page);
        if (url.isBlank()) return false;
        try {
            URI uri = URI.create(url);
            String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
            String path = uri.getPath() != null ? uri.getPath().toLowerCase(Locale.ROOT) : "";
            return "login.51job.com".equals(host) || "passport.51job.com".equals(host)
                    || path.contains("/login") || path.contains("/signin");
        } catch (Exception e) {
            return false;
        }
    }
}
