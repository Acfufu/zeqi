package com.zeqi.worker.liepin;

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
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 猎聘「在线简历」只读同步实现（TODO-12）。
 * <p>
 * 严格单向只读（平台 → 择栖），支持 404 自动回退与个人中心导航发现真实在线简历页，严禁将错误页或导航样板当作简历落库。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LiepinPlatformResumeProvider implements PlatformResumeProvider {

    private static final String DOMAIN = "liepin.com";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final String LIEPIN_RESUME_URL = "https://c.liepin.com/resume/edit";
    private static final List<String> LIEPIN_RESUME_FALLBACK_URLS = List.of(
            "https://c.liepin.com/resume/edit",
            "https://c.liepin.com/resume/getresumelist",
            "https://c.liepin.com/resume/showresumedetail"
    );
    private static final String LIEPIN_NAV_ANCHOR_URL = "https://c.liepin.com/";

    private final PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private PlatformRiskCooldown platformRiskCooldown;

    @Override
    public boolean supportsResumeSync(String platform) {
        return ScoringModels.PLATFORM_LIEPIN.equals(ScoringModels.normalizePlatform(platform));
    }

    @Override
    public PlatformResumeFetchResult fetchOnlineResume(String platform) {
        if (playwrightManager == null) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_LIEPIN,
                    PlatformResumeModels.STATUS_ERROR, "浏览器管理器未就绪");
        }
        String key = PlatformWebReadUtils.toManagerPlatformKey(ScoringModels.PLATFORM_LIEPIN);
        if (!playwrightManager.isLoggedIn(key) && !playwrightManager.hasSavedSession(key)) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_LIEPIN,
                    PlatformResumeModels.STATUS_NOT_LOGGED_IN, "请先登录猎聘后再同步在线简历");
        }
        try {
            return playwrightManager.callWithReadOnlyTab(key, this::fetchLiepinOnlineResumeInTab);
        } catch (Exception e) {
            log.warn("猎聘只读同步在线简历失败: {}", e.getMessage());
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_LIEPIN,
                    PlatformResumeModels.STATUS_ERROR, "读取猎聘在线简历失败，请确认登录状态后重试");
        }
    }

    private PlatformResumeFetchResult fetchLiepinOnlineResumeInTab(Page page) {
        List<CapturedJson> capturedBodies = new CopyOnWriteArrayList<>();
        page.onRequestFinished(req -> {
            try {
                Response resp = req.response();
                if (resp != null && PlatformWebReadUtils.isResumeApiUrl(resp.url(), DOMAIN)) {
                    PlatformWebReadUtils.captureJsonBodySafe(resp, capturedBodies);
                }
            } catch (Exception ignored) {}
        });

        LinkedList<String> candidates = new LinkedList<>(LIEPIN_RESUME_FALLBACK_URLS);
        Set<String> tried = new HashSet<>();
        boolean discoveredFromNav = false;
        ParsedLiepinResume parsed = null;
        String domMarkdown = null;
        LinkedHashSet<String> attachments = new LinkedHashSet<>();

        while (!candidates.isEmpty()) {
            String targetUrl = candidates.pollFirst();
            if (targetUrl == null || !tried.add(targetUrl)) continue;

            try {
                page.navigate(targetUrl, new Page.NavigateOptions()
                        .setTimeout(25_000)
                        .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
            } catch (com.microsoft.playwright.PlaywrightException e) {
                if (isVerify(page)) {
                    if (platformRiskCooldown != null) platformRiskCooldown.recordPause(ScoringModels.PLATFORM_LIEPIN, Instant.now());
                    return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_LIEPIN,
                            PlatformResumeModels.STATUS_RISK_PAUSED, "读取猎聘在线简历时触发安全验证，已暂停保护账号");
                }
                if (isLogin(page)) {
                    return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_LIEPIN,
                            PlatformResumeModels.STATUS_NOT_LOGGED_IN, "猎聘登录态已失效，请重新登录");
                }
                capturedBodies.clear();
                log.debug("猎聘简历页导航失败，将尝试备用入口");
                continue;
            }
            PlatformWebReadUtils.waitUntil(page, () -> pickBestResume(capturedBodies) != null
                    || PlatformWebReadUtils.isPageNotFound(page)
                    || isVerify(page) || isLogin(page), 8_500);

            if (isVerify(page)) {
                if (platformRiskCooldown != null) platformRiskCooldown.recordPause(ScoringModels.PLATFORM_LIEPIN, Instant.now());
                return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_LIEPIN,
                        PlatformResumeModels.STATUS_RISK_PAUSED, "读取猎聘在线简历时触发安全验证，已暂停保护账号");
            }
            if (isLogin(page)) {
                return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_LIEPIN,
                        PlatformResumeModels.STATUS_NOT_LOGGED_IN, "猎聘登录态已失效，请重新登录");
            }

            parsed = pickBestResume(capturedBodies);
            if (parsed != null && parsed.attachments() != null) attachments.addAll(parsed.attachments());

            if (!PlatformWebReadUtils.isPageNotFound(page)) {
                attachments.addAll(PlatformWebReadUtils.extractAttachmentNamesFromDom(page));
                if (parsed == null) {
                    domMarkdown = PlatformWebReadUtils.extractResumeDomText(page,
                            List.of("[class*='resume-detail']", "[class*='resume-edit']", "[class*='resume-box']",
                                    "[class*='resume-main']", "[class*='resume-content']", "[class*='cresume']",
                                    "[class*='resume']", "main", "#root", "#app"),
                            "猎聘在线简历");
                }
            }

            if (parsed != null || (domMarkdown != null
                    && PlatformWebReadUtils.countEffectiveChars(domMarkdown) >= PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS)) {
                break;
            }

            // 候选路径均未命中时，从个人中心收藏页导航栏动态发现真实「在线简历/我的简历」链接
            if (candidates.isEmpty() && !discoveredFromNav) {
                discoveredFromNav = true;
                try {
                    page.navigate(LIEPIN_NAV_ANCHOR_URL, new Page.NavigateOptions()
                            .setTimeout(20_000)
                            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                    page.waitForTimeout(1500);
                    String navResume = PlatformWebReadUtils.discoverNavUrl(
                            page,
                            List.of("在线简历", "我的简历", "编辑简历", "/resume"),
                            List.of("liepin.com"));
                    if (navResume != null && !tried.contains(navResume)) {
                        candidates.add(navResume);
                    }
                } catch (Exception ignored) {}
            }
        }

        String markdown = parsed != null ? parsed.markdown() : domMarkdown;
        if (markdown == null || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) {
            log.info("猎聘在线简历正文未确认（落地页={}，捕获接口={}，附件={}）",
                    PlatformWebReadUtils.stripQueryForLog(PlatformWebReadUtils.safePageUrl(page)),
                    PlatformWebReadUtils.summarizeApiPaths(capturedBodies), attachments.size());
            String hint = attachments.isEmpty()
                    ? "未在猎聘读取到完整的在线简历正文，请先完善猎聘在线简历或直接导入本地 PDF / Word 简历"
                    : "猎聘在线简历正文较空（检测到 " + attachments.size() + " 份平台附件），建议直接上传本地 PDF / Word 简历原件";
            return new PlatformResumeFetchResult(
                    ScoringModels.PLATFORM_LIEPIN, PlatformResumeModels.STATUS_EMPTY, hint,
                    "猎聘在线简历", null, PlatformResumeModels.SOURCE_ONLINE_RESUME,
                    new ArrayList<>(attachments)
            );
        }

        String title = parsed != null && parsed.title() != null && !parsed.title().isBlank()
                ? parsed.title() : "猎聘在线简历";
        log.info("猎聘在线简历只读同步成功：title={}, chars={}, attachments={}", title, markdown.length(), attachments.size());
        return PlatformResumeFetchResult.success(
                ScoringModels.PLATFORM_LIEPIN,
                "已从猎聘同步在线简历",
                title,
                markdown,
                new ArrayList<>(attachments)
        );
    }

    // ==================== 纯函数静态解析（支持单测） ====================

    public record ParsedLiepinResume(String title, String markdown, List<String> attachments) {}

    private static ParsedLiepinResume pickBestResume(List<CapturedJson> bodies) {
        if (bodies == null) return null;
        ParsedLiepinResume best = null;
        int bestLen = 0;
        for (CapturedJson b : bodies) {
            ParsedLiepinResume cand = parseResumeResponse(b);
            if (cand == null || cand.markdown() == null) continue;
            int len = PlatformWebReadUtils.countEffectiveChars(cand.markdown());
            if (len > bestLen) {
                best = cand;
                bestLen = len;
            }
        }
        return bestLen >= PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS ? best : null;
    }

    public static ParsedLiepinResume parseResumeResponse(CapturedJson snapshot) {
        return PlatformWebReadUtils.isResumeApiUrl(snapshot.url(), DOMAIN) ? parseResumeJsonSnapshot(snapshot.body()) : null;
    }

    public static ParsedLiepinResume parseResumeJsonSnapshot(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            JsonNode root = MAPPER.readTree(body);
            if (root == null || !root.isObject()) return null;
            return parseResumeNodeRecursive(root, 0);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 兼容猎聘 api-batch/parallel 批量打包响应（data 为数组或按接口名映射的子响应对象）。
     */
    private static ParsedLiepinResume parseResumeNodeRecursive(JsonNode root, int depth) {
        if (depth > 3 || !validResumeEnvelope(root)) return null;

        // 1. 优先尝试直接解析当前节点
        ParsedLiepinResume direct = parseSingleResumeObject(unwrapResumeNode(root, 0));
        if (direct != null && direct.markdown() != null
                && PlatformWebReadUtils.countEffectiveChars(direct.markdown()) >= PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) {
            return direct;
        }

        // 2. 若为 api-batch/parallel 打包响应，遍历 data 数组或子字段寻找最完整的简历子响应
        JsonNode dataNode = root.get("data");
        ParsedLiepinResume best = direct;
        int bestLen = best != null && best.markdown() != null ? PlatformWebReadUtils.countEffectiveChars(best.markdown()) : 0;
        if (dataNode != null && dataNode.isArray()) {
            for (JsonNode child : dataNode) {
                ParsedLiepinResume sub = parseResumeNodeRecursive(child, depth + 1);
                if (sub != null && sub.markdown() != null) {
                    int len = PlatformWebReadUtils.countEffectiveChars(sub.markdown());
                    if (len > bestLen) { best = sub; bestLen = len; }
                }
            }
        } else if (dataNode != null && dataNode.isObject()) {
            Iterator<String> names = dataNode.fieldNames();
            while (names.hasNext()) {
                JsonNode child = dataNode.get(names.next());
                if (child != null && child.isObject()) {
                    ParsedLiepinResume sub = parseResumeNodeRecursive(child, depth + 1);
                    if (sub != null && sub.markdown() != null) {
                        int len = PlatformWebReadUtils.countEffectiveChars(sub.markdown());
                        if (len > bestLen) { best = sub; bestLen = len; }
                    }
                }
            }
        }
        return best;
    }

    private static ParsedLiepinResume parseSingleResumeObject(JsonNode data) {
        if (data == null || !data.isObject()) return null;
        try {

            JsonNode base = PlatformWebReadUtils.firstObject(data,
                    "resBasicInfo", "baseInfo", "basicInfo", "userInfo", "personalInfo", "userBase");
            List<String> baseFacts = new ArrayList<>();
            if (base != null) {
                addFact(baseFacts, "学历", PlatformWebReadUtils.firstText(base, "eduLevelName", "degreeName", "education", "degree", "eduLevel"));
                addFact(baseFacts, "工作年限", PlatformWebReadUtils.firstText(base, "workYearsShow", "workYears", "workExperience"));
                addFact(baseFacts, "所在城市", PlatformWebReadUtils.firstText(base, "dqName", "cityName", "dq", "city"));
                addFact(baseFacts, "求职状态", PlatformWebReadUtils.firstText(base, "workStatusName", "jobStatusName", "workStatus"));
            }

            String advantage = PlatformWebReadUtils.firstText(data,
                    "selfEvaluation", "selfDesc", "advantage", "summary", "introduce", "resSelfIntro");
            if (advantage == null) {
                JsonNode introObj = PlatformWebReadUtils.firstObject(data, "resSelfIntro", "selfIntro", "selfEvaluation");
                if (introObj != null) {
                    advantage = PlatformWebReadUtils.firstText(introObj, "content", "selfEvaluation", "desc", "text");
                }
            }
            if (advantage == null && base != null) {
                advantage = PlatformWebReadUtils.firstText(base, "selfEvaluation", "advantage", "introduce");
            }

            String explicitAdvantage = PlatformWebReadUtils.firstNonBlank(
                    PlatformWebReadUtils.firstText(data, "selfEvaluation", "advantage", "selfDesc", "personalAdvantage"),
                    PlatformWebReadUtils.firstText(base, "selfEvaluation", "advantage", "selfDesc"),
                    PlatformWebReadUtils.firstText(PlatformWebReadUtils.firstObject(data, "resSelfIntro"), "content", "selfIntro", "introduce", "text"));

            List<String> expectLines = new ArrayList<>();
            JsonNode expects = PlatformWebReadUtils.firstArray(data, "expectList", "jobExpectList", "expectJobs", "resExpects");
            if (expects != null) {
                for (JsonNode it : expects) {
                    String pos = PlatformWebReadUtils.firstText(it, "jobTitle", "expectJobTitle", "positionName", "title");
                    String city = PlatformWebReadUtils.firstText(it, "dqName", "cityName", "dq");
                    String sal = PlatformWebReadUtils.firstText(it, "salaryDesc", "expectSalary", "salaryShow", "salary");
                    String line = PlatformWebReadUtils.buildExpectLabel(pos, city, sal);
                    if (!line.isBlank()) expectLines.add("- " + line);
                }
            }

            List<String> skills = PlatformWebReadUtils.extractStringList(
                    PlatformWebReadUtils.firstArray(data, "skillList", "skills", "skillTags", "resSkills"),
                    "skillName", "name", "tagName"
            );

            List<String> workBlocks = new ArrayList<>();
            JsonNode works = PlatformWebReadUtils.firstArray(data,
                    "workExpList", "workExperiences", "workList", "resWorkExps", "workExperienceList");
            if (works != null) {
                for (JsonNode w : works) {
                    String comp = PlatformWebReadUtils.firstText(w, "compName", "companyName", "company");
                    String role = PlatformWebReadUtils.firstText(w, "jobTitle", "positionName", "title", "position");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(w, "startDate", "beginDate", "startTime"),
                            PlatformWebReadUtils.firstText(w, "endDate", "endTime"));
                    String desc = PlatformWebReadUtils.firstText(w, "duties", "workDesc", "jobDescription", "description", "content", "duty");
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
                    "projectExpList", "projectExperiences", "projectList", "resProjectExps");
            if (projects != null) {
                for (JsonNode p : projects) {
                    String name = PlatformWebReadUtils.firstText(p, "projectName", "name", "title");
                    String role = PlatformWebReadUtils.firstText(p, "role", "projectRole", "jobTitle");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(p, "startDate", "beginDate", "startTime"),
                            PlatformWebReadUtils.firstText(p, "endDate", "endTime"));
                    String desc = PlatformWebReadUtils.firstText(p, "projectDesc", "description", "duties", "achievement", "content");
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
                    "eduExpList", "educationList", "eduList", "resEduExps", "educationExperiences");
            if (edus != null) {
                for (JsonNode e : edus) {
                    String school = PlatformWebReadUtils.firstText(e, "schoolName", "school");
                    String major = PlatformWebReadUtils.firstText(e, "speciality", "majorName", "major");
                    String degree = PlatformWebReadUtils.firstText(e, "eduLevelName", "degreeName", "degree", "eduLevel");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(e, "startDate", "beginDate", "startTime"),
                            PlatformWebReadUtils.firstText(e, "endDate", "endTime"));
                    String line = String.join(" · ", Arrays.asList(school, major, degree).stream()
                            .filter(s -> s != null && !s.isBlank()).toList());
                    if (!line.isBlank()) {
                        eduBlocks.add("- " + line + (!period.isBlank() ? "（" + period + "）" : ""));
                    }
                }
            }

            List<String> attachments = PlatformWebReadUtils.extractStringList(
                    PlatformWebReadUtils.firstArray(data, "attachList", "attachments", "attachmentList", "resAttachList"),
                    "fileName", "attachName", "name", "title"
            );

            boolean hasHistory = !workBlocks.isEmpty() || !eduBlocks.isEmpty() || !projectBlocks.isEmpty();
            boolean hasProfile = !baseFacts.isEmpty() && explicitAdvantage != null;
            boolean hasContent = hasHistory || hasProfile || !expectLines.isEmpty() || !skills.isEmpty();
            if (!hasContent) return null;

            String md = PlatformWebReadUtils.buildResumeMarkdown(
                    "猎聘在线简历",
                    String.join("；", baseFacts),
                    advantage, expectLines, skills, workBlocks, projectBlocks, eduBlocks
            );
            return new ParsedLiepinResume("猎聘在线简历", md, attachments);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean validResumeEnvelope(JsonNode root) {
        return PlatformWebReadUtils.validBusinessEnvelope(root, Set.of("0", "200"), "flag", Set.of("1"), false);
    }

    private static JsonNode unwrapResumeNode(JsonNode node, int depth) {
        if (node == null || !node.isObject() || depth > 4) return node;
        for (String key : List.of("data", "resumeInfo", "resumeDetail", "resume", "resDetail", "detail")) {
            JsonNode child = PlatformWebReadUtils.getFieldIgnoreCase(node, key);
            if (validResumeEnvelope(child)) {
                JsonNode unwrapped = unwrapResumeNode(child, depth + 1);
                if (unwrapped != null && hasResumeSectionKeys(unwrapped)) return unwrapped;
            }
        }
        return validResumeEnvelope(node.get("data")) ? node.get("data") : node;
    }

    private static boolean hasResumeSectionKeys(JsonNode n) {
        return PlatformWebReadUtils.firstArray(n,
                "workExpList", "workExperiences", "workList", "resWorkExps",
                "eduExpList", "educationList", "eduList", "resEduExps",
                "projectExpList", "projectExperiences", "projectList", "resProjectExps",
                "skillList", "skills", "resSkills") != null
                || PlatformWebReadUtils.firstObject(n, "resBasicInfo", "resSelfIntro") != null
                || PlatformWebReadUtils.firstText(n, "selfEvaluation", "advantage", "selfDesc") != null;
    }

    private static void addFact(List<String> out, String label, String val) {
        if (val != null && !val.isBlank()) out.add(label + "：" + val.trim());
    }

    private static String buildPeriod(String start, String end) {
        return PlatformWebReadUtils.formatResumePeriod(start, end);
    }

    private static boolean isVerify(Page page) {
        String url = PlatformWebReadUtils.safePageUrl(page);
        if (PlatformWebReadUtils.isCommonVerificationUrl(url)) return true;
        try {
            return page.locator(".geetest_panel:visible, .nc-container:visible, [class*='captcha-modal']:visible, iframe[src*='captcha']:visible, iframe[src*='turing']:visible").count() > 0;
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
            return "passport.liepin.com".equals(host) || path.equals("/login") || path.startsWith("/login/")
                    || path.contains("/signin");
        } catch (Exception e) {
            return false;
        }
    }
}
