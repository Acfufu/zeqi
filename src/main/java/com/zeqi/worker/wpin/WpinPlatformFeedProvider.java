package com.zeqi.worker.wpin;

import com.microsoft.playwright.Page;
import com.zeqi.application.scoring.dto.PlatformExpectationModels.*;
import static com.zeqi.application.scoring.dto.PlatformExpectationModels.*;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.PlatformExpectationProvider;
import com.zeqi.application.scoring.service.PlatformFavoriteSyncer;
import com.zeqi.application.service.PlatformRiskCooldown;
import com.zeqi.worker.manager.PlaywrightManager;
import com.zeqi.worker.utils.PlatformWebReadUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外聘网（wpin）只读「平台自选求职期望探测」与「职位收藏夹同步」实现。
 * <p>
 * 严格单向只读（外聘网个人中心 → 择栖），零写操作：
 * - 自选期望读取 `/personal/resume_list.htm` -> `/personal/resume_edit/pid/{pid}.htm` 的 `#positionJobintention`
 *   （`data-sub="intention_jobs"`、`district`、`wage`、`trade`）并探测 `/personal/index.htm` 匹配推荐流入口；
 * - 收藏夹读取 `/personal/jobs_favorites.htm`，同步职位名称、公司、海外地区、薪资与职位关闭状态。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WpinPlatformFeedProvider implements PlatformExpectationProvider, PlatformFavoriteSyncer {

    public static final String WPIN_PERSONAL_INDEX_URL = WpinCollector.BASE_URL + "/personal/index.htm";
    public static final String WPIN_RESUME_LIST_URL = WpinCollector.BASE_URL + "/personal/resume_list.htm";
    public static final String WPIN_FAVORITES_URL = WpinCollector.BASE_URL + "/personal/jobs_favorites.htm";

    private static final String RESUME_LIST_PATH = "/personal/resume_list.htm";
    private static final Pattern RESUME_PID_PATTERN = Pattern.compile(
            "/(?:personal/resume_edit/pid/|resume/resume-show-)([0-9]{1,18})\\.htm", Pattern.CASE_INSENSITIVE);
    private static final Pattern RESUME_LIST_PAGER = Pattern.compile(
            "(?is)href\\s*=\\s*[\"'][^\"']*/personal/resume_list(?:/[^\"']*page/|\\.htm\\?[^\"']*page=)(?:[2-9]|[1-9][0-9]+)(?![0-9])");
    private static final Pattern EMPTY_RESUME_LIST = Pattern.compile("暂无(?:在线)?简历|(?:还未|没有|尚未)创建(?:在线)?简历|还没有(?:在线)?简历");
    private static final Pattern MATCHING_LINK_PATTERN = Pattern.compile(
            "(?is)<a\\b[^>]*\\shref\\s*=\\s*[\"']((?:https://www\\.wpinjobs\\.com)?/personal/jobs_matching_list[^\"']*)[\"'][^>]*>(.*?)</a>");
    private static final Pattern INTENTION_CONTAINER = Pattern.compile(
            "(?is)<(div|section)\\b[^>]*\\sid\\s*=\\s*[\"']positionJobintention[\"'][^>]*>");
    private static final Pattern INTENTION_JOBS = Pattern.compile("(?is)<span\\b[^>]*\\sdata-sub\\s*=\\s*[\"']intention_jobs[\"'][^>]*>.*?</span>");
    private static final Pattern FAV_JOB_LINK_PATTERN = Pattern.compile(
            "(?is)<a[^>]*href=[\"'](?:https?://www\\.wpinjobs\\.com)?(/jobs/jobs-show-(\\d+)-\\.htm)[\"'][^>]*>(.*?)</a>"
    );
    private static final Pattern FAV_COMPANY_LINK_PATTERN = Pattern.compile(
            "(?is)<a[^>]*href=[\"'][^\"']*company-show-\\d+-\\.htm[\"'][^>]*>(.*?)</a>"
    );

    private final PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private PlatformRiskCooldown platformRiskCooldown;

    @Override
    public boolean supportsExpectationDetection(String platform) {
        return ScoringModels.PLATFORM_WPIN.equals(ScoringModels.normalizePlatform(platform));
    }

    @Override
    public boolean supportsFavoriteSync(String platform) {
        return ScoringModels.PLATFORM_WPIN.equals(ScoringModels.normalizePlatform(platform));
    }

    @Override
    public ExpectationDetectionResult detectExpectations(String platform) {
        if (playwrightManager == null) {
            return ExpectationDetectionResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_ERROR, "浏览器管理器未就绪");
        }
        if (!playwrightManager.isLoggedIn(ScoringModels.PLATFORM_WPIN)
                && !playwrightManager.hasSavedSession(ScoringModels.PLATFORM_WPIN)) {
            return ExpectationDetectionResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_NOT_LOGGED_IN,
                    "请先登录外聘网后再同步自选求职期望");
        }
        try {
            return playwrightManager.callWithReadOnlyTab(ScoringModels.PLATFORM_WPIN, this::detectExpectationsInTab);
        } catch (Exception e) {
            log.warn("外聘网只读探测自选求职期望失败: {}", e.getMessage());
            return ExpectationDetectionResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_ERROR,
                    "探测外聘网自选期望失败，请确认登录状态后重试");
        }
    }

    @Override
    public FavoriteListFetchResult fetchFavoriteList(String platform) {
        if (playwrightManager == null) {
            return FavoriteListFetchResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_ERROR, "浏览器管理器未就绪");
        }
        if (!playwrightManager.isLoggedIn(ScoringModels.PLATFORM_WPIN)
                && !playwrightManager.hasSavedSession(ScoringModels.PLATFORM_WPIN)) {
            return FavoriteListFetchResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_NOT_LOGGED_IN,
                    "请先登录外聘网后再同步职位收藏夹");
        }
        try {
            return playwrightManager.callWithReadOnlyTab(ScoringModels.PLATFORM_WPIN, this::fetchFavoritesInTab);
        } catch (Exception e) {
            log.warn("外聘网只读拉取收藏列表失败: {}", e.getMessage());
            return FavoriteListFetchResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_ERROR,
                    "读取外聘网收藏夹失败，请确认登录状态后重试");
        }
    }

    private ExpectationDetectionResult detectExpectationsInTab(Page page) {
        WpinReadPage index = WpinReadPage.navigate(page, WPIN_PERSONAL_INDEX_URL, 700);
        String interrupt = accountReadInterrupt(index);
        if (interrupt != null) return expectationReadError(interrupt);
        boolean indexRead = index.isSuccess() && index.isAtPath("/personal/index.htm");
        String indexHtml = indexRead ? index.html() : "";
        List<MatchingFeed> matchingFeeds = extractMatchingFeeds(indexHtml);
        LinkedHashSet<String> pids = new LinkedHashSet<>(extractResumePids(indexHtml));

        WpinReadPage resumeList = WpinReadPage.readInPage(page, WPIN_RESUME_LIST_URL);
        interrupt = accountReadInterrupt(resumeList);
        if (interrupt != null) return expectationReadError(interrupt);
        boolean complete = false;
        if (resumeList.isSuccess() && resumeList.isAtPath(RESUME_LIST_PATH)) {
            String html = resumeList.html();
            List<String> listedPids = extractResumePids(html);
            pids.addAll(listedPids);
            complete = indexRead && (!listedPids.isEmpty() || EMPTY_RESUME_LIST.matcher(stripTags(removeNonContent(html))).find())
                    && !RESUME_LIST_PAGER.matcher(html).find();
        }

        Map<String, DetectedExpectation> detected = new LinkedHashMap<>();
        for (String pid : pids) {
            String editPath = "/personal/resume_edit/pid/" + pid + ".htm";
            WpinReadPage edit = WpinReadPage.readInPage(page, WpinCollector.BASE_URL + editPath);
            interrupt = accountReadInterrupt(edit);
            if (interrupt != null) {
                complete = false;
                break;
            }
            String section = edit.isSuccess() && edit.isAtPath(editPath) ? extractIntentionSection(edit.html()) : null;
            if (section == null) {
                complete = false;
                continue;
            }
            String positions = extractDataSubValue(section, "intention_jobs");
            if (isNonBlank(positions) && (positions.endsWith("...") || positions.endsWith("…"))) {
                complete = false;
                continue;
            }
            for (DetectedExpectation item : parseIntentions(section, pid)) {
                detected.putIfAbsent(item.expectId(), item);
            }
        }

        if (detected.isEmpty() && !complete) {
            return expectationReadError(interrupt != null ? interrupt : STATUS_ERROR);
        }
        if (detected.isEmpty()) {
            return ExpectationDetectionResult.success(ScoringModels.PLATFORM_WPIN,
                    "未在外聘网在线简历中检测到已填写的求职意向，你仍可直接按求职方向关键词采集", List.of(), true);
        }
        boolean soleCompleteIntention = complete && detected.size() == 1;
        List<DetectedExpectation> items = detected.values().stream()
                .map(item -> withMatchingFeed(item, matchingFeeds, soleCompleteIntention))
                .toList();
        return ExpectationDetectionResult.success(ScoringModels.PLATFORM_WPIN,
                complete ? "已同步外聘网 " + items.size() + " 条自选求职期望" : "外聘网简历只读取到部分结果，已保留原有期望绑定",
                items, complete);
    }

    private FavoriteListFetchResult fetchFavoritesInTab(Page page) {
        WpinReadPage response = WpinReadPage.navigate(page, WPIN_FAVORITES_URL, 700);
        String interrupt = accountReadInterrupt(response);
        if (STATUS_NOT_LOGGED_IN.equals(interrupt)) {
            return FavoriteListFetchResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_NOT_LOGGED_IN,
                    "外聘网登录态已失效，请重新登录");
        }
        if (STATUS_RISK_PAUSED.equals(interrupt)) {
            return FavoriteListFetchResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_RISK_PAUSED,
                    "读取外聘网职位收藏夹时遇到阿里云安全验证，已自动暂停");
        }
        if (!response.isSuccess() || !response.isAtPath("/personal/jobs_favorites.htm")) {
            return FavoriteListFetchResult.ofError(ScoringModels.PLATFORM_WPIN, STATUS_ERROR, "未能确认外聘网收藏列表，请稍后重试");
        }
        List<PlatformFavoriteItem> items = parseFavoritesHtml(response.html());
        return FavoriteListFetchResult.success(ScoringModels.PLATFORM_WPIN,
                items.isEmpty() ? "外聘网职位收藏夹当前为空" : ("已读取外聘网 " + items.size() + " 条收藏岗位"),
                items);
    }

    // ==================== 纯函数静态解析（支持单元测试） ====================

    public static List<String> extractResumePids(String html) {
        if (!isNonBlank(html)) return List.of();
        LinkedHashSet<String> pids = new LinkedHashSet<>();
        Matcher m = RESUME_PID_PATTERN.matcher(removeNonContent(html));
        while (m.find()) {
            pids.add(m.group(1));
        }
        return new ArrayList<>(pids);
    }

    private record MatchingFeed(String positionLabel, String path) {}

    private static List<MatchingFeed> extractMatchingFeeds(String html) {
        List<MatchingFeed> feeds = new ArrayList<>();
        Matcher links = MATCHING_LINK_PATTERN.matcher(removeNonContent(html));
        while (links.find()) {
            String url = links.group(1).replace("&amp;", "&");
            String path = WpinCollector.matchingFeedUrl(url);
            if (path != null) feeds.add(new MatchingFeed(normalizeIdentity(stripTags(links.group(2))), path));
        }
        return feeds;
    }

    private static DetectedExpectation withMatchingFeed(DetectedExpectation item, List<MatchingFeed> feeds, boolean soleIntention) {
        String position = normalizeIdentity(item.positionName());
        List<String> paths = feeds.stream()
                .filter(link -> position.equals(link.positionLabel()))
                .map(MatchingFeed::path).distinct().toList();
        if (paths.isEmpty() && soleIntention) {
            paths = feeds.stream().filter(link -> link.positionLabel()
                            .matches("(?:查看|更多|我的)?(?:职位匹配|职位推荐|匹配职位|匹配岗位|推荐职位|推荐岗位)?(?:列表|更多)?"))
                    .map(MatchingFeed::path).distinct().toList();
        }
        if (paths.size() != 1) return item;
        return new DetectedExpectation(item.expectId(), item.expectLabel(), item.positionName(), item.positionCode(),
                item.cityName(), item.cityCode(), item.salaryDesc(), item.salaryMinK(), item.salaryMaxK(), paths.getFirst());
    }

    /**
     * 解析外聘网 `/personal/resume_edit/pid/{pid}.htm` 中 `#positionJobintention` 块的求职意向。
     */
    public static List<DetectedExpectation> parseExpectationsFromResumeEditHtml(
            String html,
            String resumePid
    ) {
        String scope = extractIntentionSection(html);
        return scope != null ? parseIntentions(scope, resumePid) : List.of();
    }

    private static String extractIntentionSection(String html) {
        if (!isNonBlank(html)) return null;
        String content = removeNonContent(html);
        Matcher opening = INTENTION_CONTAINER.matcher(content);
        if (!opening.find()) return null;
        String section = WpinReadPage.elementBody(content, opening);
        return section != null && INTENTION_JOBS.matcher(section).find() ? section : null;
    }

    private static List<DetectedExpectation> parseIntentions(String scope, String resumePid) {
        String rawJobs = extractDataSubValue(scope, "intention_jobs");
        String district = extractDataSubValue(scope, "district");
        String wage = extractDataSubValue(scope, "wage");
        if (!isNonBlank(rawJobs) || rawJobs.endsWith("...") || rawJobs.endsWith("…")) {
            return List.of();
        }
        String cleanDistrict = normalizeDistrict(district);
        String cleanWage = isNonBlank(wage) ? wage.trim() : null;
        int[] salaryRange = PlatformWebReadUtils.parseSalaryKRange(cleanWage);
        Integer minK = salaryRange != null ? salaryRange[0] : null;
        Integer maxK = salaryRange != null ? salaryRange[1] : null;

        List<DetectedExpectation> out = new ArrayList<>();
        String[] parts = rawJobs.split("[,，、;；]+");
        for (String p : parts) {
            String pos = p.trim();
            if (pos.isEmpty() || List.of("不限", "请选择", "未填写").contains(pos)) continue;
            String expectId = "wpin:" + resumePid + ":" + escapeIdentity(pos) + ":" + escapeIdentity(cleanDistrict);
            String label = isNonBlank(cleanDistrict) ? (pos + " · " + cleanDistrict) : pos;
            out.add(new DetectedExpectation(
                    expectId,
                    label,
                    pos,
                    null,
                    cleanDistrict,
                    null,
                    cleanWage,
                    minK,
                    maxK
            ));
        }
        return out;
    }

    private static String escapeIdentity(String value) {
        return normalizeIdentity(value).replace("%", "%25").replace(":", "%3A");
    }

    private static String normalizeIdentity(String value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC)
                .strip().replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /**
     * 解析外聘网 `/personal/jobs_favorites.htm` 职位收藏夹列表。
     */
    public static List<PlatformFavoriteItem> parseFavoritesHtml(String html) {
        if (!isNonBlank(html)) return List.of();
        String scope = html;
        int mainIdx = html.indexOf("favorites_th");
        if (mainIdx >= 0) {
            scope = html.substring(mainIdx);
        }
        if (scope.contains("list_empty") || scope.contains("res_empty")) {
            return List.of();
        }

        Map<String, PlatformFavoriteItem> dedup = new LinkedHashMap<>();
        String[] rows = scope.split("(?i)<div[^>]*class=[\"'][^\"']*(?:favorites_list|J_hoverbut)[^\"']*[\"'][^>]*>");
        for (int i = 1; i < rows.length; i++) {
            String row = rows[i];
            if (row.length() > 3500) row = row.substring(0, 3500);
            Matcher jm = FAV_JOB_LINK_PATTERN.matcher(row);
            if (!jm.find()) continue;
            String relUrl = jm.group(1);
            String jid = jm.group(2);
            String jobName = stripTags(jm.group(3));
            if (!isNonBlank(jobName)) continue;

            Matcher cm = FAV_COMPANY_LINK_PATTERN.matcher(row);
            String companyName = cm.find() ? stripTags(cm.group(1)) : "";

            String td3 = extractDivByClass(row, "td3");
            String td4 = extractDivByClass(row, "td4");
            String location = WpinCollector.sanitizeLocation(td3);
            String salary = stripTags(td4);
            boolean closed = row.contains("已关闭") || row.contains("停止招聘")
                    || row.matches("(?is).*class=[\"'][^\"']*\\b(?:gray|close)\\b[^\"']*[\"'].*jobs-show-" + Pattern.quote(jid) + ".*");

            dedup.putIfAbsent(jid, new PlatformFavoriteItem(
                    jid,
                    null,
                    jobName,
                    companyName,
                    isNonBlank(salary) ? salary : null,
                    location,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    WpinCollector.BASE_URL + relUrl,
                    null,
                    closed,
                    !closed
            ));
        }
        return new ArrayList<>(dedup.values());
    }

    private static String extractDataSubValue(String html, String subName) {
        Pattern p = Pattern.compile(
                "(?is)<span\\b(?=[^>]*\\sdata-sub\\s*=\\s*[\"']" + Pattern.quote(subName) + "[\"'])([^>]*)>(.*?)</span>"
        );
        Matcher m = p.matcher(html);
        if (!m.find()) return null;
        Matcher title = Pattern.compile("(?is)\\stitle\\s*=\\s*[\"']([^\"']+)[\"']").matcher(m.group(1));
        return title.find() ? stripTags(title.group(1)) : stripTags(m.group(2));
    }

    private static String extractDivByClass(String html, String cls) {
        Pattern p = Pattern.compile("(?is)<div[^>]*class=[\"'][^\"']*\\b" + Pattern.quote(cls) + "\\b[^\"']*[\"'][^>]*>(.*?)</div>");
        Matcher m = p.matcher(html);
        return m.find() ? stripTags(m.group(1)) : "";
    }

    private static String normalizeDistrict(String raw) {
        if (!isNonBlank(raw)) return null;
        String t = raw.trim();
        if ("不限".equals(t) || "不限地区".equals(t) || "中国大陆".equals(t)) {
            return null;
        }
        return t;
    }

    private String accountReadInterrupt(WpinReadPage response) {
        if (response.isRiskPage()) {
            if (platformRiskCooldown != null) platformRiskCooldown.recordPause(ScoringModels.PLATFORM_WPIN, Instant.now());
            return STATUS_RISK_PAUSED;
        }
        if (response.isLoginPage()) {
            playwrightManager.invalidateWpinLogin();
            return STATUS_NOT_LOGGED_IN;
        }
        return null;
    }

    private static ExpectationDetectionResult expectationReadError(String status) {
        String message = switch (status) {
            case STATUS_NOT_LOGGED_IN -> "外聘网登录态已失效，请重新登录";
            case STATUS_RISK_PAUSED -> "读取外聘网求职意向时遇到阿里云安全验证，已自动暂停";
            default -> "未能完整读取外聘网简历，已保留原有期望绑定，请稍后重试";
        };
        return ExpectationDetectionResult.ofError(ScoringModels.PLATFORM_WPIN, status, message);
    }

    private static String removeNonContent(String html) {
        return html == null ? "" : html.replaceAll("(?is)<!--.*?-->|<(script|style)\\b[^>]*>.*?</\\1>", "");
    }

    private static String stripTags(String raw) {
        if (!isNonBlank(raw)) return "";
        return raw.replaceAll("(?s)<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
