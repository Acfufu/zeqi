package com.zeqi.worker.wpin;

import com.microsoft.playwright.Page;
import com.zeqi.application.scoring.dto.PlatformResumeModels;
import com.zeqi.application.scoring.dto.PlatformResumeModels.PlatformResumeFetchResult;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.PlatformResumeProvider;
import com.zeqi.application.service.PlatformRiskCooldown;
import com.zeqi.worker.manager.PlaywrightManager;
import com.zeqi.worker.utils.PlatformWebReadUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外聘网（wpin）「在线简历」单向只读同步实现。
 * 读取 `/personal/resume_list.htm` 定位默认简历 PID，再拉取 `/resume/resume-show-{pid}.htm`（回退 `/personal/resume_edit/pid/{pid}.htm`）
 * 抽取结构化 Markdown，供「简历中心」本地脱敏后落库。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WpinPlatformResumeProvider implements PlatformResumeProvider {

    private static final Pattern RESUME_SHOW_LINK = Pattern.compile(
            "(?is)<a[^>]*href=[\"'](/resume/resume-show-(\\d+)\\.htm)[\"'][^>]*>(.*?)</a>"
    );
    private static final Pattern CONTAINER_OPEN = Pattern.compile("(?is)<(div|main|section|table)(?=\\s|>)([^>]*)>");
    private static final Pattern CONTAINER_ATTRIBUTE = Pattern.compile("(?is)\\s(?:class|id)\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern RESUME_HEADINGS = Pattern.compile("求职意向|工作经历|教育经历|自我评价|项目经历|实习经历|自我描述");
    private static final Set<String> RESUME_CONTAINERS = Set.of("resume_show", "res_show", "mainbox");

    private final PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private PlatformRiskCooldown platformRiskCooldown;

    @Override
    public boolean supportsResumeSync(String platform) {
        return ScoringModels.PLATFORM_WPIN.equals(ScoringModels.normalizePlatform(platform));
    }

    @Override
    public PlatformResumeFetchResult fetchOnlineResume(String platform) {
        if (playwrightManager == null) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_WPIN,
                    PlatformResumeModels.STATUS_ERROR, "浏览器管理器未就绪");
        }
        if (!playwrightManager.isLoggedIn(ScoringModels.PLATFORM_WPIN)
                && !playwrightManager.hasSavedSession(ScoringModels.PLATFORM_WPIN)) {
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_WPIN,
                    PlatformResumeModels.STATUS_NOT_LOGGED_IN, "请先登录外聘网后再同步在线简历");
        }
        try {
            return playwrightManager.callWithReadOnlyTab(ScoringModels.PLATFORM_WPIN, this::fetchOnlineResumeInTab);
        } catch (Exception e) {
            log.warn("外聘网只读同步在线简历失败: {}", e.getMessage());
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_WPIN,
                    PlatformResumeModels.STATUS_ERROR, "读取外聘网在线简历失败，请确认登录状态后重试");
        }
    }

    private PlatformResumeFetchResult fetchOnlineResumeInTab(Page page) {
        WpinReadPage list = WpinReadPage.navigate(page, WpinPlatformFeedProvider.WPIN_RESUME_LIST_URL, 700);
        PlatformResumeFetchResult interrupt = accountReadError(list);
        if (interrupt != null) return interrupt;
        if (!list.isSuccess() || !list.isAtPath("/personal/resume_list.htm")) {
            return invalidResumePage();
        }

        String listHtml = removeNonContent(list.html());
        String pid = null;
        String title = "外聘网在线简历";
        Matcher m = RESUME_SHOW_LINK.matcher(listHtml);
        if (m.find()) {
            pid = m.group(2);
            String rawTitle = stripTags(m.group(3));
            if (isNonBlank(rawTitle)) title = rawTitle;
        }
        if (pid == null) {
            List<String> pids = WpinPlatformFeedProvider.extractResumePids(listHtml);
            if (!pids.isEmpty()) pid = pids.get(0);
        }
        if (pid == null) {
            return new PlatformResumeFetchResult(
                    ScoringModels.PLATFORM_WPIN, PlatformResumeModels.STATUS_EMPTY,
                    "未在外聘网检测到在线简历，请先在外聘网创建简历或直接导入本地 PDF / Word 简历",
                    title, null, PlatformResumeModels.SOURCE_ONLINE_RESUME, List.of()
            );
        }

        String showPath = "/resume/resume-show-" + pid + ".htm";
        WpinReadPage show = WpinReadPage.readInPage(page, WpinCollector.BASE_URL + showPath);
        interrupt = accountReadError(show);
        if (interrupt != null) return interrupt;
        String markdown = show.isSuccess() && show.isAtPath(showPath) ? parseResumeShowHtmlToMarkdown(show.html(), title) : null;

        if (markdown == null) {
            String editPath = "/personal/resume_edit/pid/" + pid + ".htm";
            WpinReadPage edit = WpinReadPage.readInPage(page, WpinCollector.BASE_URL + editPath);
            interrupt = accountReadError(edit);
            if (interrupt != null) return interrupt;
            if (!edit.isSuccess() || !edit.isAtPath(editPath)) {
                return invalidResumePage();
            }
            markdown = parseResumeEditHtmlToMarkdown(edit.html(), title);
        }

        if (markdown == null) {
            return new PlatformResumeFetchResult(
                    ScoringModels.PLATFORM_WPIN, PlatformResumeModels.STATUS_EMPTY,
                    "外聘网在线简历正文内容较少，建议先完善外聘网在线简历或直接上传本地 PDF / Word 原件",
                    title, null, PlatformResumeModels.SOURCE_ONLINE_RESUME, List.of()
            );
        }

        return PlatformResumeFetchResult.success(
                ScoringModels.PLATFORM_WPIN,
                "已从外聘网同步在线简历",
                title,
                markdown,
                List.of()
        );
    }

    /**
     * 解析 `/resume/resume-show-{pid}.htm` 预览页为干净 Markdown（纯函数可单测）。
     */
    public static String parseResumeShowHtmlToMarkdown(String html, String title) {
        if (!isNonBlank(html)) return null;
        String content = removeNonContent(html);
        Matcher openings = CONTAINER_OPEN.matcher(content);
        while (openings.find()) {
            if (!isResumeContainer(openings.group(2))) continue;
            String scope = WpinReadPage.elementBody(content, openings);
            if (scope == null) continue;
            String markdown = formatResumeBody(scope, title);
            if (markdown != null) return markdown;
        }
        return null;
    }

    private static boolean isResumeContainer(String attributes) {
        Matcher tokens = CONTAINER_ATTRIBUTE.matcher(attributes);
        while (tokens.find()) {
            for (String name : tokens.group(1).split("\\s+")) {
                if (RESUME_CONTAINERS.contains(name)) return true;
            }
        }
        return false;
    }

    private static String formatResumeBody(String scope, String title) {
        String cleaned = scope
                .replaceAll("(?is)<(?:header|footer|nav)[^>]*>.*?</(?:header|footer|nav)>", "")
                .replaceAll("(?i)<(?:br|/p|/div|/tr|/li|/h[1-6])\\s*/?>", "\n")
                .replaceAll("(?s)<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&");
        List<String> lines = new ArrayList<>();
        for (String rawLine : cleaned.split("\\r?\\n")) {
            String line = rawLine.replaceAll("\\s+", " ").trim();
            if (line.length() < 2) continue;
            if (line.contains("外聘网") && (line.contains("版权") || line.contains("ICP") || line.contains("登录"))) continue;
            lines.add(line);
        }
        return validatedMarkdown(String.join("\n", lines), title);
    }

    /**
     * 从 `/personal/resume_edit/pid/{pid}.htm` 提取可见模块（基本信息、求职意向、工作/教育经历、自我描述）。
     */
    public static String parseResumeEditHtmlToMarkdown(String html, String title) {
        if (!isNonBlank(html)) return null;
        StringBuilder sb = new StringBuilder();

        // 提取 .items 展示块（剔除隐藏的 .itemsform 编辑表单）
        String withoutForms = removeNonContent(html)
                .replaceAll("(?is)<div[^>]*class=[\"'][^\"']*itemsform[^\"']*[\"'][^>]*>.*?</div>\\s*</div>\\s*</div>", "");
        Pattern boxPattern = Pattern.compile("(?is)<div[^>]*class=[\"'][^\"']*\\bitems\\b[^\"']*[\"'][^>]*>(.*?)</table>");
        Matcher m = boxPattern.matcher(withoutForms);
        while (m.find()) {
            String block = m.group(1)
                    .replaceAll("(?i)<(?:br|/tr|/p|/div)\\s*/?>", "\n")
                    .replaceAll("(?s)<[^>]+>", " ")
                    .replace("&nbsp;", " ");
            for (String rawLine : block.split("\\r?\\n")) {
                String line = rawLine.replaceAll("\\s+", " ").trim();
                if (line.length() < 2 || "修改".equals(line) || "添加".equals(line)) continue;
                sb.append(line).append("\n");
            }
            sb.append("\n");
        }
        return validatedMarkdown(sb.toString().trim(), title);
    }

    private static String validatedMarkdown(String body, String title) {
        if (!RESUME_HEADINGS.matcher(body).find()
                || PlatformWebReadUtils.countEffectiveChars(body) < PlatformWebReadUtils.MIN_USABLE_RESUME_CHARS) return null;
        return "# " + (isNonBlank(title) ? title.trim() : "外聘网在线简历") + "\n\n" + body;
    }

    private PlatformResumeFetchResult accountReadError(WpinReadPage response) {
        if (response.isRiskPage()) {
            if (platformRiskCooldown != null) platformRiskCooldown.recordPause(ScoringModels.PLATFORM_WPIN, Instant.now());
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_WPIN,
                    PlatformResumeModels.STATUS_RISK_PAUSED, "读取外聘网在线简历时触发阿里云安全验证，已自动暂停");
        }
        if (response.isLoginPage()) {
            playwrightManager.invalidateWpinLogin();
            return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_WPIN,
                    PlatformResumeModels.STATUS_NOT_LOGGED_IN, "外聘网登录态已失效，请重新登录");
        }
        return null;
    }

    private static PlatformResumeFetchResult invalidResumePage() {
        return PlatformResumeFetchResult.ofError(ScoringModels.PLATFORM_WPIN,
                PlatformResumeModels.STATUS_ERROR, "外聘网未返回可确认的简历页面，请稍后重试");
    }

    private static String stripTags(String raw) {
        if (!isNonBlank(raw)) return "";
        return raw.replaceAll("(?s)<[^>]+>", " ").replace("&nbsp;", " ").replaceAll("\\s+", " ").trim();
    }

    private static String removeNonContent(String html) {
        return html.replaceAll("(?is)<!--.*?-->|<(script|style)\\b[^>]*>.*?</\\1>", "");
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
