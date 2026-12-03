package com.zeqi.worker.zhilian;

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
 * 智联招聘「在线简历」只读同步实现（TODO-11）。
 * <p>
 * 严格单向只读（平台 → 择栖）：短生命周期临时 Tab 访问 https://i.zhaopin.com/resume，
 * 全量捕获同站点 JSON 并等待真实简历正文返回，辅以清洗后的 DOM 容器抽取兜底（绝不落库页头/页脚/ICP 样板）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ZhilianPlatformResumeProvider implements PlatformResumeProvider {

    private static final String DOMAIN = "zhaopin.com";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final String ZHILIAN_RESUME_URL = "https://i.zhaopin.com/resume";

    private final PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private PlatformRiskCooldown platformRiskCooldown;

    @Override
    public boolean supportsResumeSync(String platform) {
        return ScoringModels.PLATFORM_ZHILIAN.equals(ScoringModels.normalizePlatform(platform));
    }

    @Override
    public PlatformResumeFetchResult fetchOnlineResume(String platform) {
        if (playwrightManager == null) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_ZHILIAN,
                    PlatformResumeModels.STATUS_ERROR, "浏览器管理器未就绪");
        }
        String key = PlatformWebReadUtils.toManagerPlatformKey(ScoringModels.PLATFORM_ZHILIAN);
        if (!playwrightManager.isLoggedIn(key) && !playwrightManager.hasSavedSession(key)) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_ZHILIAN,
                    PlatformResumeModels.STATUS_NOT_LOGGED_IN, "请先登录智联招聘后再同步在线简历");
        }
        try {
            return playwrightManager.callWithReadOnlyTab(key, this::fetchZhilianOnlineResumeInTab);
        } catch (Exception e) {
            log.warn("智联只读同步在线简历失败: {}", e.getMessage());
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_ZHILIAN,
                    PlatformResumeModels.STATUS_ERROR, "读取智联在线简历失败，请确认登录状态后重试");
        }
    }

    private PlatformResumeFetchResult fetchZhilianOnlineResumeInTab(Page page) {
        List<CapturedJson> capturedBodies = new CopyOnWriteArrayList<>();
        page.onRequestFinished(req -> {
            try {
                Response resp = req.response();
                if (resp != null && PlatformWebReadUtils.isResumeApiUrl(resp.url(), DOMAIN)) {
                    PlatformWebReadUtils.captureJsonBodySafe(resp, capturedBodies);
                }
            } catch (Exception ignored) {}
        });

        page.navigate(ZHILIAN_RESUME_URL, new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        PlatformWebReadUtils.waitUntil(page, () -> pickBestResume(capturedBodies) != null
                || isVerify(page) || isLogin(page), 9_000);

        if (isVerify(page)) {
            if (platformRiskCooldown != null) platformRiskCooldown.recordPause(ScoringModels.PLATFORM_ZHILIAN, Instant.now());
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_ZHILIAN,
                    PlatformResumeModels.STATUS_RISK_PAUSED, "读取智联在线简历时触发安全验证，已暂停保护账号");
        }
        if (isLogin(page)) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_ZHILIAN,
                    PlatformResumeModels.STATUS_NOT_LOGGED_IN, "智联招聘登录态已失效，请重新登录");
        }

        ParsedPlatformResume parsed = pickBestResume(capturedBodies);
        if (parsed == null) {
            List<CapturedJson> directBodies = PlatformWebReadUtils.fetchCandidateJsonInPage(page, List.of(
                    "https://fe-api.zhaopin.com/c/i/resume/detail",
                    "https://fe-api.zhaopin.com/c/i/user/resume/detail"
            ));
            parsed = pickBestResume(directBodies);
        }

        LinkedHashSet<String> attachments = new LinkedHashSet<>();
        if (parsed != null && parsed.attachments() != null) attachments.addAll(parsed.attachments());
        attachments.addAll(PlatformWebReadUtils.extractAttachmentNamesFromDom(page));

        String markdown = parsed != null ? parsed.markdown() : null;
        if (markdown == null || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) {
            String domText = PlatformWebReadUtils.extractResumeDomText(page,
                    List.of("[class*='resume-detail']", "[class*='resume-content']", ".resume-main",
                            "[class*='resume-box']", "[class*='resume-wrap']", "main"),
                    "智联招聘在线简历");
            if (domText != null) markdown = domText;
        }

        if (markdown == null || PlatformWebReadUtils.countEffectiveChars(markdown) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) {
            log.info("智联在线简历正文未确认（落地页={}，捕获接口={}，附件={}）",
                    PlatformWebReadUtils.stripQueryForLog(PlatformWebReadUtils.safePageUrl(page)),
                    PlatformWebReadUtils.summarizeApiPaths(capturedBodies), attachments.size());
            String hint = attachments.isEmpty()
                    ? "未在智联招聘读取到完整的在线简历正文，请先完善智联在线简历或直接导入本地 PDF / Word 简历"
                    : "智联在线简历正文较空（检测到 " + attachments.size() + " 份平台附件），建议直接上传本地 PDF / Word 简历原件";
            return new PlatformResumeFetchResult(
                    ScoringModels.PLATFORM_ZHILIAN, PlatformResumeModels.STATUS_EMPTY, hint,
                    "智联招聘在线简历", null, PlatformResumeModels.SOURCE_ONLINE_RESUME,
                    new ArrayList<>(attachments)
            );
        }

        String title = parsed != null && parsed.title() != null && !parsed.title().isBlank()
                ? parsed.title() : "智联招聘在线简历";
        log.info("智联在线简历只读同步成功：title={}, chars={}, attachments={}", title, markdown.length(), attachments.size());
        return PlatformResumeFetchResult.success(
                ScoringModels.PLATFORM_ZHILIAN,
                "已从智联招聘同步在线简历",
                title,
                markdown,
                new ArrayList<>(attachments)
        );
    }

    // ==================== 纯函数静态解析（支持单测） ====================

    public record ParsedPlatformResume(String title, String markdown, List<String> attachments) {}

    private static ParsedPlatformResume pickBestResume(List<CapturedJson> bodies) {
        if (bodies == null) return null;
        ParsedPlatformResume best = null;
        int bestLen = 0;
        for (CapturedJson b : bodies) {
            ParsedPlatformResume candidate = parseResumeResponse(b);
            if (candidate == null || candidate.markdown() == null) continue;
            int len = PlatformWebReadUtils.countEffectiveChars(candidate.markdown());
            if (len > bestLen) {
                best = candidate;
                bestLen = len;
            }
        }
        return bestLen >= PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS ? best : null;
    }

    public static ParsedPlatformResume parseResumeResponse(CapturedJson snapshot) {
        return PlatformWebReadUtils.isResumeApiUrl(snapshot.url(), DOMAIN) ? parseResumeJsonSnapshot(snapshot.body()) : null;
    }

    public static ParsedPlatformResume parseResumeJsonSnapshot(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            JsonNode root = MAPPER.readTree(body);
            if (!validResumeEnvelope(root)) return null;
            JsonNode data = unwrapResumeNode(root, 0);
            if (data == null || !data.isObject()) return null;

            JsonNode base = PlatformWebReadUtils.firstObject(data,
                    "userInfo", "baseInfo", "basicInfo", "personalInfo", "userMaster", "resumeBase");
            List<String> baseFacts = new ArrayList<>();
            if (base != null) {
                addFact(baseFacts, "学历", PlatformWebReadUtils.firstText(base, "educationName", "degreeName", "education", "degree", "highestDegree"));
                addFact(baseFacts, "工作年限", PlatformWebReadUtils.firstText(base, "workYearsName", "workExperience", "workYears", "workingYears"));
                addFact(baseFacts, "所在城市", PlatformWebReadUtils.firstText(base, "cityName", "currentCityName", "city", "liveCity"));
                addFact(baseFacts, "求职状态", PlatformWebReadUtils.firstText(base, "jobStatusName", "currentStatus", "jobStatus"));
            }

            String advantage = PlatformWebReadUtils.firstText(data,
                    "selfEvaluation", "advantage", "personalAdvantage", "summary", "introduce", "comment", "selfDesc", "selfComment", "highlight");
            if (advantage == null && base != null) {
                advantage = PlatformWebReadUtils.firstText(base, "selfEvaluation", "advantage", "summary", "comment", "selfComment");
            }
            JsonNode evalObj = PlatformWebReadUtils.firstObject(data, "evaluation", "selfEvaluation", "personalAdvantage", "comment");
            if (advantage == null && evalObj != null) {
                advantage = PlatformWebReadUtils.firstText(evalObj, "content", "description", "comment", "text", "summary");
            }

            String explicitAdvantage = PlatformWebReadUtils.firstNonBlank(
                    PlatformWebReadUtils.firstText(data, "selfEvaluation", "advantage", "personalAdvantage", "selfDesc", "selfComment"),
                    PlatformWebReadUtils.firstText(base, "selfEvaluation", "advantage", "selfComment"),
                    PlatformWebReadUtils.firstText(evalObj, "content", "description", "comment", "text", "summary"));

            List<String> expectLines = new ArrayList<>();
            JsonNode intents = PlatformWebReadUtils.firstArray(data, "intentionList", "jobIntentionList", "expectList", "jobIntentions", "purposes");
            if (intents != null) {
                for (JsonNode it : intents) {
                    String pos = PlatformWebReadUtils.firstText(it, "positionName", "jobTypeName", "expectJobName", "subJobTypeName", "title");
                    String city = PlatformWebReadUtils.firstText(it, "cityName", "workCity", "city");
                    String sal = PlatformWebReadUtils.firstText(it, "salaryDesc", "salaryName", "salary");
                    String line = PlatformWebReadUtils.buildExpectLabel(pos, city, sal);
                    if (!line.isBlank()) expectLines.add("- " + line);
                }
            } else {
                JsonNode singleIntent = PlatformWebReadUtils.firstObject(data, "jobIntention", "intention", "expectInfo", "purpose");
                if (singleIntent != null) {
                    String line = PlatformWebReadUtils.buildExpectLabel(
                            PlatformWebReadUtils.firstText(singleIntent, "positionName", "jobTypeName", "subJobTypeName", "title"),
                            PlatformWebReadUtils.firstText(singleIntent, "cityName", "workCity", "city"),
                            PlatformWebReadUtils.firstText(singleIntent, "salaryDesc", "salaryName", "salary")
                    );
                    if (!line.isBlank()) expectLines.add("- " + line);
                }
            }

            List<String> skills = PlatformWebReadUtils.extractStringList(
                    PlatformWebReadUtils.firstArray(data, "skillList", "skills", "skillTags", "professionalSkills", "specialSkills"),
                    "skillName", "name", "tagName", "title"
            );

            List<String> workBlocks = new ArrayList<>();
            JsonNode works = PlatformWebReadUtils.firstArray(data,
                    "workExperiences", "workExpList", "workExperienceList", "workList", "workExperience");
            if (works != null) {
                for (JsonNode w : works) {
                    String comp = PlatformWebReadUtils.firstText(w, "companyName", "orgName", "company");
                    String role = PlatformWebReadUtils.firstText(w, "jobTitle", "positionName", "position", "title", "jobName");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(w, "startDate", "beginDate", "startTime", "dateStart"),
                            PlatformWebReadUtils.firstText(w, "endDate", "endTime", "dateEnd"));
                    String desc = PlatformWebReadUtils.firstText(w,
                            "jobDescription", "workDescription", "workDesc", "jobDesc", "workContent",
                            "description", "content", "responsibility", "duty", "duties", "performance", "achievements", "summary", "detail");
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
                    "projectExperiences", "projectExpList", "projectList", "projectExperience");
            if (projects != null) {
                for (JsonNode p : projects) {
                    String name = PlatformWebReadUtils.firstText(p, "projectName", "name", "title");
                    String role = PlatformWebReadUtils.firstText(p, "role", "projectRole", "position");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(p, "startDate", "beginDate", "startTime", "dateStart"),
                            PlatformWebReadUtils.firstText(p, "endDate", "endTime", "dateEnd"));
                    String desc = PlatformWebReadUtils.firstText(p, "projectDescription", "description", "responsibility", "content");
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
                    "educationExperiences", "educationList", "eduExpList", "eduList", "educationExperience", "eduExperiences", "educations");
            if (edus != null) {
                for (JsonNode e : edus) {
                    String school = PlatformWebReadUtils.firstText(e, "schoolName", "school", "university");
                    String major = PlatformWebReadUtils.firstText(e, "majorName", "major", "specialty");
                    String degree = PlatformWebReadUtils.firstText(e, "educationName", "degreeName", "degree", "education");
                    String period = buildPeriod(PlatformWebReadUtils.firstText(e, "startDate", "beginDate", "startTime", "dateStart"),
                            PlatformWebReadUtils.firstText(e, "endDate", "endTime", "dateEnd"));
                    String line = String.join(" · ", Arrays.asList(school, major, degree).stream()
                            .filter(s -> s != null && !s.isBlank()).toList());
                    if (!line.isBlank()) {
                        eduBlocks.add("- " + line + (!period.isBlank() ? "（" + period + "）" : ""));
                    }
                }
            }

            List<String> attachments = PlatformWebReadUtils.extractStringList(
                    PlatformWebReadUtils.firstArray(data, "attachmentList", "attachments", "annexList", "attachResumes"),
                    "fileName", "name", "attachName", "title"
            );

            boolean hasHistory = !workBlocks.isEmpty() || !eduBlocks.isEmpty() || !projectBlocks.isEmpty();
            boolean hasProfile = !baseFacts.isEmpty() && explicitAdvantage != null;
            boolean hasContent = hasHistory || hasProfile || !expectLines.isEmpty() || !skills.isEmpty();
            if (!hasContent) return null;

            String md = PlatformWebReadUtils.buildResumeMarkdown(
                    "智联招聘在线简历",
                    String.join("；", baseFacts),
                    advantage, expectLines, skills, workBlocks, projectBlocks, eduBlocks
            );
            return new ParsedPlatformResume("智联招聘在线简历", md, attachments);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean validResumeEnvelope(JsonNode root) {
        return PlatformWebReadUtils.validBusinessEnvelope(root, Set.of("0", "200"), "status", Set.of("0", "1", "200", "ok"), false);
    }

    private static JsonNode unwrapResumeNode(JsonNode node, int depth) {
        if (node == null || !node.isObject() || depth > 4) return node;
        for (String key : List.of("data", "resumeDetail", "resumeContent", "resume", "detail", "userResume")) {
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
                "workExperiences", "workExpList", "workExperienceList", "workList", "workExperience",
                "educationExperiences", "educationList", "eduExpList", "eduList", "educationExperience",
                "projectExperiences", "projectExpList", "projectList", "projectExperience",
                "skillList", "skills", "professionalSkills") != null
                || PlatformWebReadUtils.firstText(n, "selfEvaluation", "advantage", "personalAdvantage") != null;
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
            return page.locator(".nc-container:visible, #nc_1_n1z:visible, .geetest_panel:visible, iframe[src*='captcha']:visible").count() > 0;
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
            return "passport.zhaopin.com".equals(host) || "login.zhaopin.com".equals(host)
                    || path.contains("/login") || path.contains("/signin");
        } catch (Exception e) {
            return false;
        }
    }
}
