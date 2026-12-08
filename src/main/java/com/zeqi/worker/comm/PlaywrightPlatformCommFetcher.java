package com.zeqi.worker.comm;

import com.zeqi.application.scoring.platform.LiepinJobKey;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.WaitUntilState;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.PlatformCommFetcher;
import com.zeqi.application.scoring.service.PlatformCommSyncService;
import com.zeqi.application.util.UserFriendlyErrorTranslator;
import com.zeqi.worker.manager.PlaywrightManager;
import com.zeqi.application.service.PlatformRiskCooldown;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T-16：基于共享 Playwright 登录上下文的四平台纯只读沟通与投递进展拉取器。
 * <p>
 * 绝对安全边界：
 * 1. 仅打开短生命周期临时标签页，监听列表/反馈接口或只读列表 DOM，用毕立即关闭；
 * 2. 严禁点击任何具体聊天会话项、严禁发送消息，保证绝不误消手机 App 的未读红点；
 * 3. 命中登录重定向或安全验证页立即优雅退回，不干扰其他平台。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PlaywrightPlatformCommFetcher implements PlatformCommFetcher {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern JOB51_ID_HTML = Pattern.compile("/(\\d+)\\.html");
    private static final Pattern JOB51_ID_PARAM = Pattern.compile("[?&]jobId=(\\d+)");
    private static final Pattern LIEPIN_JOB_ID = Pattern.compile("/job/(\\d+)\\.shtml");
    private static final Pattern BOSS_DETAIL_PATH = Pattern.compile("^/job_detail/([A-Za-z0-9_-]+)\\.html/?$");
    private static final Pattern CARD_INTERVIEW_PATTERN = Pattern.compile(
            "面试邀请|向您发起了面试|邀您面试|发起面试|视频面试邀请|线下面试邀请|面试通知"
    );
    private static final Pattern CARD_EXCHANGE_CONTACT_PATTERN = Pattern.compile(
            "交换微信|交换电话|请求交换|换微信|联系方式|加您微信|加个微信|发个微信|微信联系"
    );
    private static final Pattern CARD_RESUME_REQUEST_PATTERN = Pattern.compile(
            "想要一份您的简历|请求发送简历|求一份简历|发送附件简历|发一份简历|发份简历|求简历|投递附件简历"
    );
    private static final Pattern ZHILIAN_DETAIL_PATH = Pattern.compile("^/jobdetail/([A-Za-z0-9_-]+)\\.html?/?$");
    private static final Pattern ZHILIAN_LEGACY_DETAIL_PATH = Pattern.compile("^/([A-Za-z0-9_-]+)\\.html?/?$");
    private static final DateTimeFormatter FLEX_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FLEX_DT_MIN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private PlatformRiskCooldown platformRiskCooldown;

    @Override
    public boolean isPlatformLoggedIn(String platform) {
        if (playwrightManager == null) return false;
        return playwrightManager.isLoggedIn(toManagerPlatformKey(platform));
    }

    @Override
    public boolean hasPlatformSavedSession(String platform) {
        if (playwrightManager == null) return false;
        return playwrightManager.hasSavedSession(toManagerPlatformKey(platform));
    }

    @Override
    public FetchedCommBatch fetchPlatformComm(String rawPlatform) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        if (playwrightManager == null) {
            return FetchedCommBatch.error(platform, "浏览器管理器未就绪");
        }
        if (!isPlatformLoggedIn(platform) && !hasPlatformSavedSession(platform)) {
            return FetchedCommBatch.skippedNotLoggedIn(platform, "未登录，已跳过");
        }
        return playwrightManager.callWithReadOnlyTab(toManagerPlatformKey(platform), page -> fetchCommInTab(platform, page));
    }

    @Override
    public boolean isPlatformHot(String platform) {
        return isPlatformLoggedIn(platform) && playwrightManager.isPlatformReady(toManagerPlatformKey(platform));
    }

    @Override
    public FetchedCommBatch fetchPlatformCommHot(String rawPlatform) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        if (playwrightManager == null) return FetchedCommBatch.error(platform, "浏览器管理器未就绪");
        return playwrightManager.callWithHotReadOnlyTab(toManagerPlatformKey(platform), page -> fetchCommInTab(platform, page))
                .orElseGet(() -> FetchedCommBatch.skippedNotLoggedIn(platform, "平台会话未在线，已跳过"));
    }

    private FetchedCommBatch fetchCommInTab(String platform, Page page) {
        return switch (platform) {
            case ScoringModels.PLATFORM_BOSS -> fetchBossComm(page);
            case ScoringModels.PLATFORM_ZHILIAN -> fetchZhilianComm(page);
            case ScoringModels.PLATFORM_LIEPIN -> fetchLiepinComm(page);
            case ScoringModels.PLATFORM_JOB51 -> fetchJob51Comm(page);
            default -> FetchedCommBatch.error(platform, "不支持的平台：" + platform);
        };
    }

    /**
     * 按需单岗只读补抓原岗详情页（仅用户主动点击时打开 1 个临时标签页，不碰聊天窗、不消未读红点）。
     */
    @Override
    public FetchedJobDetail fetchSingleJobDetail(String rawPlatform, String rawJobUrl, String externalJobKey) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        if (playwrightManager == null) {
            return FetchedJobDetail.error("浏览器管理器未就绪");
        }
        String targetUrl = resolveSingleJobDetailUrl(platform, rawJobUrl, externalJobKey);
        String targetKey = detailJobKey(platform, targetUrl);
        if (targetKey == null) {
            return FetchedJobDetail.error("该条动态缺少可用的原岗详情链接");
        }
        String expectedKey = isMatchingPlatformDetailKey(platform, externalJobKey, targetKey)
                ? externalJobKey.trim() : targetKey;
        try {
            return playwrightManager.callWithReadOnlyTab(toManagerPlatformKey(platform), page -> {
                try {
                    return switch (platform) {
                        case ScoringModels.PLATFORM_BOSS -> fetchBossSingleDetail(page, targetUrl, targetKey);
                        case ScoringModels.PLATFORM_ZHILIAN -> fetchZhilianSingleDetail(page, targetUrl, targetKey);
                        case ScoringModels.PLATFORM_LIEPIN -> fetchLiepinSingleDetail(page, targetUrl, expectedKey);
                        case ScoringModels.PLATFORM_JOB51 -> fetchJob51SingleDetail(page, targetUrl, targetKey);
                        default -> FetchedJobDetail.error("不支持的平台：" + platform);
                    };
                } catch (PlaywrightException e) {
                    FetchedJobDetail blocked = checkDetailPage(platform, page);
                    if (blocked != null) return blocked;
                    throw e;
                }
            });
        } catch (Exception e) {
            log.warn("按需只读拉取 {} 单岗详情失败", platform, e);
            return FetchedJobDetail.error(UserFriendlyErrorTranslator.translate(e, "拉取原岗 JD 失败"));
        }
    }

    public static String resolveSingleJobDetailUrl(String rawPlatform, String rawJobUrl, String externalJobKey) {
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        String key = externalJobKey != null ? externalJobKey.trim() : "";
        URI supplied = parseUri(rawJobUrl);
        if (supplied != null && !supplied.isAbsolute()) {
            String base = switch (platform) {
                case ScoringModels.PLATFORM_BOSS -> "https://www.zhipin.com/";
                case ScoringModels.PLATFORM_ZHILIAN -> "https://www.zhaopin.com/";
                case ScoringModels.PLATFORM_LIEPIN -> "https://www.liepin.com/";
                case ScoringModels.PLATFORM_JOB51 -> "https://we.51job.com/";
                default -> null;
            };
            if (base != null) supplied = URI.create(base).resolve(supplied);
        }
        String url = supplied != null ? supplied.toString() : null;
        String suppliedKey = detailJobKey(platform, url);
        if (suppliedKey != null && (key.isEmpty() || isMatchingPlatformDetailKey(platform, key, suppliedKey))) return url;
        String keyPattern = ScoringModels.PLATFORM_JOB51.equals(platform) || ScoringModels.PLATFORM_LIEPIN.equals(platform)
                ? "[0-9]{1,18}" : "[A-Za-z0-9_-]+";
        if (!key.matches(keyPattern)) return null;
        return switch (platform) {
            case ScoringModels.PLATFORM_BOSS -> "https://www.zhipin.com/job_detail/" + key + ".html";
            case ScoringModels.PLATFORM_ZHILIAN -> "https://www.zhaopin.com/jobdetail/" + key + ".htm";
            case ScoringModels.PLATFORM_LIEPIN -> "https://www.liepin.com/job/" + key + ".shtml";
            case ScoringModels.PLATFORM_JOB51 -> "https://jobs.51job.com/all/" + key + ".html";
            default -> null;
        };
    }

    public static boolean isMatchingPlatformDetailKey(String rawPlatform, String expectedKey, String actualKey) {
        if (expectedKey == null || actualKey == null) return false;
        if (ScoringModels.PLATFORM_LIEPIN.equals(ScoringModels.normalizePlatform(rawPlatform))) {
            return LiepinJobKey.matches(expectedKey, actualKey);
        }
        return !expectedKey.isBlank() && expectedKey.trim().equals(actualKey.trim());
    }

    public static boolean isAllowedDetailUrl(String rawPlatform, String rawUrl) {
        URI uri = parseUri(rawUrl);
        if (uri == null || uri.getUserInfo() != null) return false;
        String scheme = lower(uri.getScheme());
        if (!"https".equals(scheme) && !"http".equals(scheme)) return false;
        String host = lower(uri.getHost());
        String platform = ScoringModels.normalizePlatform(rawPlatform);
        return switch (platform) {
            case ScoringModels.PLATFORM_BOSS -> host.equals("zhipin.com") || host.endsWith(".zhipin.com");
            case ScoringModels.PLATFORM_ZHILIAN -> host.equals("zhaopin.com") || host.endsWith(".zhaopin.com");
            case ScoringModels.PLATFORM_LIEPIN -> host.equals("liepin.com") || host.endsWith(".liepin.com");
            case ScoringModels.PLATFORM_JOB51 -> host.equals("51job.com") || host.endsWith(".51job.com");
            default -> false;
        };
    }

    private static String detailJobKey(String platform, String url) {
        if (!isAllowedDetailUrl(platform, url)) return null;
        URI uri = parseUri(url);
        String path = uri.getPath();
        return switch (platform) {
            case ScoringModels.PLATFORM_BOSS -> matchedPathId(BOSS_DETAIL_PATH, path);
            case ScoringModels.PLATFORM_ZHILIAN -> "jobs.zhaopin.com".equals(lower(uri.getHost()))
                    ? matchedPathId(ZHILIAN_LEGACY_DETAIL_PATH, path) : matchedPathId(ZHILIAN_DETAIL_PATH, path);
            case ScoringModels.PLATFORM_LIEPIN -> extractLiepinJobId(path);
            case ScoringModels.PLATFORM_JOB51 -> {
                if ("jobs.51job.com".equals(lower(uri.getHost()))) yield extractJob51Id(path);
                if ("/pc/jobdetail".equalsIgnoreCase(path) || "/pc/jobdetail/".equalsIgnoreCase(path)) {
                    yield extractJob51Id(url);
                }
                yield null;
            }
            default -> null;
        };
    }

    private static String matchedPathId(Pattern pattern, String path) {
        Matcher match = pattern.matcher(path);
        return match.matches() ? match.group(1) : null;
    }

    private static FetchedJobDetail wrongJobPage() {
        return FetchedJobDetail.error("详情链接没有打开对应岗位，无法确认岗位状态");
    }

    private FetchedJobDetail fetchBossSingleDetail(Page page, String targetUrl, String externalJobKey) {
        List<String> apiPayloads = new CopyOnWriteArrayList<>();
        page.onResponse((Response resp) -> {
            try {
                if (resp.status() == 200 && resp.url() != null && resp.url().contains("/wapi/zpgeek/job/detail.json")) {
                    String body = resp.text();
                    if (body != null && body.startsWith("{")) apiPayloads.add(body);
                }
            } catch (Exception ignored) {}
        });

        page.navigate(targetUrl, new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        waitUntil(page, () -> !apiPayloads.isEmpty() || isBossLoginOrVerify(page) || hasBossDetailDom(page), 7_000);
        FetchedJobDetail blocked = checkDetailPage(ScoringModels.PLATFORM_BOSS, page);
        if (blocked != null) return blocked;
        String landedUrl = safeUrl(page);
        if (!externalJobKey.equals(detailJobKey(ScoringModels.PLATFORM_BOSS, landedUrl))) return wrongJobPage();

        for (String payload : apiPayloads) {
            FetchedJobDetail parsed = parseBossJobDetailJson(payload, landedUrl);
            if (parsed != null && STATUS_SUCCESS.equals(parsed.status())) {
                return parsed;
            }
            if (parsed != null && STATUS_CLOSED.equals(parsed.status())) {
                return parsed;
            }
        }

        Map<String, Object> dom = evaluateDetailMap(page, """
            () => {
              const txt = (sel) => {
                const el = document.querySelector(sel);
                return el ? (el.innerText || el.textContent || '').trim() : '';
              };
              const bodyText = (document.body?.innerText || '').slice(0, 600);
              const jobStatus = txt('.job-status, .job-op .btn-startchat, .error-content');
              const closed = /职位已关闭|岗位已关闭|该职位已下线|职位不存在|已停止招聘|停止招聘/.test(jobStatus + ' ' + bodyText);
              const labels = Array.from(document.querySelectorAll('.job-keyword-list li, .job-tags span'))
                .map(el => (el.textContent || '').trim()).filter(Boolean).slice(0, 12);
              const compMeta = Array.from(document.querySelectorAll('.sider-company p'))
                .map(el => (el.innerText || '').trim()).filter(Boolean);
              const hrAttr = txt('.boss-info-attr');
              return {
                closed,
                jobName: txt('.info-primary .name h1, .job-primary .name h1, h1'),
                salary: txt('.info-primary .salary, .job-primary .salary'),
                location: txt('.info-primary .text-city, .text-desc.text-city'),
                experience: txt('.info-primary .text-experiece, .text-desc.text-experiece'),
                degree: txt('.info-primary .text-degree, .text-desc.text-degree'),
                companyName: txt('.sider-company a[ka="job-detail-company_custompage"], .company-info a[title], .sider-company .company-name'),
                companyAddress: txt('.location-address'),
                companyMeta: compMeta.join(' | '),
                hrName: txt('.job-boss-info .name, .boss-info-attr').split(/[\\n·]/)[0]?.trim() || '',
                hrPosition: hrAttr,
                hrActiveStatus: txt('.boss-active-time, .boss-online-tag'),
                jobDescription: txt('.job-sec-text, .job-detail-section .job-sec-text'),
                jobLabels: labels.join(',')
              };
            }
            """);
        return parseSingleJobDetailDom(ScoringModels.PLATFORM_BOSS, dom, safeUrl(page), externalJobKey);
    }

    private boolean hasBossDetailDom(Page page) {
        try {
            Object ok = page.evaluate("() => Boolean(document.querySelector('.job-sec-text, .job-status, .error-content'))");
            return Boolean.TRUE.equals(ok);
        } catch (Exception ignored) {
            return false;
        }
    }

    private FetchedJobDetail fetchZhilianSingleDetail(Page page, String targetUrl, String externalJobKey) {
        page.navigate(targetUrl, new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        page.waitForTimeout(2500);
        FetchedJobDetail blocked = checkDetailPage(ScoringModels.PLATFORM_ZHILIAN, page);
        if (blocked != null) return blocked;
        if (!externalJobKey.equals(detailJobKey(ScoringModels.PLATFORM_ZHILIAN, safeUrl(page)))) return wrongJobPage();
        Map<String, Object> dom = evaluateDetailMap(page, """
            () => {
              const txt = (sel) => {
                const el = document.querySelector(sel);
                return el ? (el.innerText || el.textContent || '').trim() : '';
              };
              const bodyText = (document.body?.innerText || '').slice(0, 500);
              const closed = /职位已下线|岗位已失效|停止招聘|该职位不存在/.test(bodyText);
              const labels = Array.from(document.querySelectorAll('.describtion__skills-item, .summary-plane__tag, .highlights__content-item'))
                .map(el => (el.textContent || '').trim()).filter(Boolean).slice(0, 12);
              const infoItems = Array.from(document.querySelectorAll('.summary-plane__info li')).map(el => (el.innerText || '').trim());
              return {
                closed,
                jobName: txt('.summary-plane__title, h1'),
                salary: txt('.summary-plane__salary'),
                location: infoItems[0] || '',
                experience: infoItems[1] || '',
                degree: infoItems[2] || '',
                companyName: txt('.company__title, .company-name'),
                companyAddress: txt('.job-address__content-text'),
                hrName: txt('.manager__detail-name'),
                hrPosition: txt('.manager__detail-job'),
                hrActiveStatus: txt('.manager__detail-active'),
                jobDescription: txt('.describtion__detail-content, .job-detail__content'),
                jobLabels: labels.join(',')
              };
            }
            """);
        return parseSingleJobDetailDom(ScoringModels.PLATFORM_ZHILIAN, dom, safeUrl(page), externalJobKey);
    }

    private FetchedJobDetail fetchLiepinSingleDetail(Page page, String targetUrl, String externalJobKey) {
        page.navigate(targetUrl, new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        page.waitForTimeout(2500);
        FetchedJobDetail blocked = checkDetailPage(ScoringModels.PLATFORM_LIEPIN, page);
        if (blocked != null) return blocked;
        if (!isMatchingPlatformDetailKey(ScoringModels.PLATFORM_LIEPIN, externalJobKey, detailJobKey(ScoringModels.PLATFORM_LIEPIN, safeUrl(page)))) return wrongJobPage();
        Map<String, Object> dom = evaluateDetailMap(page, """
            () => {
              const txt = (sel) => {
                const el = document.querySelector(sel);
                return el ? (el.innerText || el.textContent || '').trim() : '';
              };
              const bodyText = (document.body?.innerText || '').slice(0, 500);
              const closed = /职位已下线|该职位已暂停|职位已关闭|抱歉，该职位不存在/.test(bodyText);
              const labels = Array.from(document.querySelectorAll('.job-intro-container .labels span, .tag-box span'))
                .map(el => (el.textContent || '').trim()).filter(Boolean).slice(0, 12);
              const props = Array.from(document.querySelectorAll('.job-properties span')).map(el => (el.innerText || '').trim()).filter(Boolean);
              return {
                closed,
                jobName: txt('.name-box .name, .job-apply-content .name, h1'),
                salary: txt('.name-box .salary, .job-apply-content .salary'),
                location: props[0] || '',
                experience: props[1] || '',
                degree: props[2] || '',
                companyName: txt('.company-info-container .name, .company-card .name'),
                companyAddress: txt('.company-other .text, .work-address'),
                hrName: txt('.recruiter-info-box .name'),
                hrPosition: txt('.recruiter-info-box .title'),
                hrActiveStatus: txt('.recruiter-info-box .active-text'),
                jobDescription: txt('.job-intro-container dd[data-selector="job-intro-content"], .job-intro-container dd'),
                jobLabels: labels.join(',')
              };
            }
            """);
        return parseSingleJobDetailDom(ScoringModels.PLATFORM_LIEPIN, dom, safeUrl(page), externalJobKey);
    }

    private FetchedJobDetail fetchJob51SingleDetail(Page page, String targetUrl, String externalJobKey) {
        page.navigate(targetUrl, new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        page.waitForTimeout(2500);
        FetchedJobDetail blocked = checkDetailPage(ScoringModels.PLATFORM_JOB51, page);
        if (blocked != null) return blocked;
        if (!externalJobKey.equals(detailJobKey(ScoringModels.PLATFORM_JOB51, safeUrl(page)))) return wrongJobPage();
        Map<String, Object> dom = evaluateDetailMap(page, """
            () => {
              const txt = (sel) => {
                const el = document.querySelector(sel);
                return el ? (el.innerText || el.textContent || '').trim() : '';
              };
              const bodyText = (document.body?.innerText || '').slice(0, 500);
              const closed = /很抱歉，你选择的职位目前已经暂停招聘|该职位已下线|职位不存在/.test(bodyText);
              const labels = Array.from(document.querySelectorAll('.t1 span, .jtag span')).map(el => (el.textContent || '').trim()).filter(Boolean).slice(0, 12);
              const msgParts = txt('.msg.ltype').split('|').map(s => s.trim()).filter(Boolean);
              return {
                closed,
                jobName: txt('.cn h1, h1'),
                salary: txt('.cn strong'),
                location: msgParts[0] || '',
                experience: msgParts[1] || '',
                degree: msgParts[2] || '',
                companyName: txt('.cname a, .com_name'),
                companyAddress: txt('.bmsg.inbox p.fp'),
                hrName: txt('.hr-name'),
                hrPosition: txt('.hr-title'),
                hrActiveStatus: txt('.hr-active'),
                jobDescription: txt('.bmsg.job_msg.inbox, .job_msg'),
                jobLabels: labels.join(',')
              };
            }
            """);
        return parseSingleJobDetailDom(ScoringModels.PLATFORM_JOB51, dom, safeUrl(page), externalJobKey);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> evaluateDetailMap(Page page, String script) {
        try {
            Object raw = page.evaluate(script);
            if (raw instanceof Map<?, ?> m) {
                return (Map<String, Object>) m;
            }
        } catch (Exception e) {
            log.debug("读取单岗详情 DOM 失败: {}", e.getMessage());
        }
        return Collections.emptyMap();
    }

    public static FetchedJobDetail parseBossJobDetailJson(String json, String fallbackUrl) {
        if (isBlank(json)) return null;
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.path("code").asInt(-1) != 0) return null;
            JsonNode data = root.path("zpData");
            JsonNode jobInfo = data.path("jobInfo");
            if (!jobInfo.isObject()) return null;
            String encryptId = readText(jobInfo, "encryptId");
            if (encryptId == null || !encryptId.equals(detailJobKey(ScoringModels.PLATFORM_BOSS, fallbackUrl))) return null;
            int invalidStatus = jobInfo.path("invalidStatus").asInt(0);
            int jobStatus = jobInfo.path("jobStatus").asInt(1);
            if (invalidStatus == 1 || jobStatus == 0) {
                return FetchedJobDetail.closed("该岗位在 Boss直聘 已关闭或下线");
            }
            JsonNode brandInfo = data.path("brandComInfo");
            JsonNode bossInfo = data.path("bossInfo");
            String encryptUserId = readText(jobInfo, "encryptUserId");
            String jobName = readText(jobInfo, "jobName");
            String jd = readText(jobInfo, "postDescription");
            if (isBlank(jd)) return null;

            List<String> labels = new ArrayList<>();
            JsonNode skills = jobInfo.path("showSkills");
            if (skills.isArray()) {
                for (JsonNode s : skills) {
                    if (s != null && !isBlank(s.asText())) labels.add(s.asText().trim());
                }
            }
            String location = firstNonBlank(readText(jobInfo, "locationName"), readText(jobInfo, "cityName"));
            String district = readText(jobInfo, "areaDistrict");
            if (!isBlank(location) && !isBlank(district) && !location.contains(district)) {
                location = location + "·" + district;
            }
            return new FetchedJobDetail(
                    STATUS_SUCCESS,
                    "已拉取 Boss直聘 原岗 JD",
                    encryptId,
                    encryptUserId,
                    jobName,
                    firstNonBlank(readText(brandInfo, "brandName"), readText(brandInfo, "comName")),
                    readText(jobInfo, "salaryDesc"),
                    location,
                    readText(jobInfo, "experienceName"),
                    readText(jobInfo, "degreeName"),
                    readText(brandInfo, "industryName"),
                    readText(brandInfo, "scaleName"),
                    readText(brandInfo, "stageName"),
                    readText(jobInfo, "address"),
                    readText(bossInfo, "name"),
                    readText(bossInfo, "title"),
                    readText(bossInfo, "activeTimeDesc"),
                    jd,
                    labels.isEmpty() ? null : String.join(",", labels),
                    !isBlank(encryptId) ? ("https://www.zhipin.com/job_detail/" + encryptId + ".html") : fallbackUrl
            );
        } catch (Exception e) {
            log.debug("解析 Boss 单岗详情 JSON 失败: {}", e.getMessage());
            return null;
        }
    }

    public static FetchedJobDetail parseSingleJobDetailDom(
            String rawPlatform,
            Map<String, Object> dom,
            String targetUrl,
            String externalJobKey
    ) {
        String actualJobKey = detailJobKey(ScoringModels.normalizePlatform(rawPlatform), targetUrl);
        if (actualJobKey == null || (!isBlank(externalJobKey)
                && !isMatchingPlatformDetailKey(rawPlatform, externalJobKey, actualJobKey))) {
            return wrongJobPage();
        }
        if (dom == null || dom.isEmpty()) {
            return FetchedJobDetail.error("未能读取到岗位详情内容");
        }
        boolean closed = Boolean.TRUE.equals(dom.get("closed"));
        String jobName = strVal(dom.get("jobName"));
        String jd = strVal(dom.get("jobDescription"));
        if (closed) {
            return FetchedJobDetail.closed("该岗位在原平台已关闭或下线，无法拉取 JD");
        }
        if (isBlank(jd) || jd.matches("(?s)^(?:(?:职位描述|岗位职责)[\\s：:]*)+$")) {
            return FetchedJobDetail.error("原岗页面暂未提供有效的 JD 正文");
        }
        String companyMeta = strVal(dom.get("companyMeta"));
        String industry = null;
        String scale = null;
        String financing = null;
        if (!isBlank(companyMeta)) {
            for (String part : companyMeta.split("\\|")) {
                String p = part.trim();
                if (p.isEmpty()) continue;
                if (p.contains("人")) scale = p;
                else if (p.contains("融资") || p.contains("上市") || p.contains("轮")) financing = p;
                else if (industry == null) industry = p;
            }
        }
        return new FetchedJobDetail(
                STATUS_SUCCESS,
                "已拉取" + ScoringModels.platformLabel(rawPlatform) + "原岗 JD",
                firstNonBlank(externalJobKey, actualJobKey),
                null,
                jobName,
                strVal(dom.get("companyName")),
                strVal(dom.get("salary")),
                strVal(dom.get("location")),
                strVal(dom.get("experience")),
                strVal(dom.get("degree")),
                industry,
                scale,
                financing,
                strVal(dom.get("companyAddress")),
                strVal(dom.get("hrName")),
                strVal(dom.get("hrPosition")),
                strVal(dom.get("hrActiveStatus")),
                jd,
                strVal(dom.get("jobLabels")),
                targetUrl
        );
    }

    // ==================== 1. Boss直聘只读同步 ====================

    private FetchedCommBatch fetchBossComm(Page page) {
        List<String> friendListPayloads = new CopyOnWriteArrayList<>();
        Set<String> interviewBossIds = Collections.synchronizedSet(new HashSet<>());

        page.onResponse((Response resp) -> {
            try {
                if (resp.status() != 200) return;
                String url = resp.url();
                if (!isAllowedDetailUrl(ScoringModels.PLATFORM_BOSS, url)) return;
                if (url.contains("/wapi/zprelation/friend/getGeekFriendList")) {
                    captureListPayload(friendListPayloads, resp.text(), PlaywrightPlatformCommFetcher::bossFriendArray);
                } else if (url.contains("/wapi/zprelation/friend/geekFilterByLabel") && url.contains("labelId=4")) {
                    collectBossInterviewIds(resp.text(), interviewBossIds);
                }
            } catch (Exception ignored) {}
        });

        page.navigate("https://www.zhipin.com/web/geek/chat", new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        waitUntil(page, () -> !friendListPayloads.isEmpty() || isBossLoginOrVerify(page), 8_000);
        FetchedCommBatch blocked = checkSyncPage(ScoringModels.PLATFORM_BOSS, page);
        if (blocked != null) return blocked;
        if (friendListPayloads.isEmpty()) return missingList(ScoringModels.PLATFORM_BOSS);

        // 轻量只读拉取「有面试」标签集合（不点击任何聊天窗口，不消未读红点）
        try {
            Object labelJson = page.evaluate("""
                async () => {
                  const controller = new AbortController();
                  const deadline = setTimeout(() => controller.abort(), 5000);
                  try {
                    const r = await fetch('/wapi/zprelation/friend/geekFilterByLabel?labelId=4', {
                      credentials: 'include', signal: controller.signal
                    });
                    return r.ok ? await r.text() : '';
                  } catch (e) { return ''; }
                  finally { clearTimeout(deadline); }
                }
                """);
            if (labelJson instanceof String s && s.startsWith("{")) {
                collectBossInterviewIds(s, interviewBossIds);
            }
        } catch (Exception ignored) {}
        blocked = checkSyncPage(ScoringModels.PLATFORM_BOSS, page);
        if (blocked != null) return blocked;

        Map<String, FetchedCommItem> merged = new LinkedHashMap<>();
        for (String payload : friendListPayloads) {
            for (FetchedCommItem item : parseBossFriendListJson(payload, interviewBossIds)) {
                mergeItem(merged, item);
            }
        }
        if (merged.isEmpty() && !confirmedEmpty(friendListPayloads, PlaywrightPlatformCommFetcher::bossFriendArray)) {
            return missingList(ScoringModels.PLATFORM_BOSS);
        }
        int unreadTotal = merged.values().stream().mapToInt(FetchedCommItem::unreadCount).sum();
        return new FetchedCommBatch(ScoringModels.PLATFORM_BOSS, STATUS_SUCCESS,
                "Boss直聘同步成功", unreadTotal, new ArrayList<>(merged.values()));
    }

    public static List<FetchedCommItem> parseBossFriendListJson(String json, Set<String> interviewBossIds) {
        List<FetchedCommItem> out = new ArrayList<>();
        if (isBlank(json)) return out;
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode list = bossFriendArray(root);
            if (list == null) return out;

            Set<String> interviewSet = interviewBossIds != null ? interviewBossIds : Set.of();
            for (JsonNode item : list) {
                if (item == null || !item.isObject()) continue;
                String encryptJobId = readText(item, "encryptJobId");
                String encryptBossId = readText(item, "encryptBossId", "encryptUid");
                String threadKey = (!isBlank(encryptJobId) && !isBlank(encryptBossId))
                        ? (encryptJobId + ":" + encryptBossId)
                        : firstNonBlank(encryptJobId, !isBlank(encryptBossId) ? "boss:" + encryptBossId : null);
                if (isBlank(threadKey)) continue;

                String brandName = readText(item, "brandName", "companyName");
                String jobName = readText(item, "jobName", "positionName", "sourceTitle");
                String hrName = readText(item, "name", "bossName");
                String hrTitle = readText(item, "title", "bossTitle");
                int unread = Math.max(0, item.path("unreadMsgCount").asInt(0));
                long bossUid = item.path("uid").asLong(0L);

                JsonNode lastInfo = item.path("lastMessageInfo");
                String preview = firstNonBlank(readText(lastInfo, "showText"), readText(item, "lastMsg"));
                long fromId = lastInfo.path("fromId").asLong(0L);
                boolean senderKnown = bossUid > 0 && fromId > 0;
                boolean confirmedFromHr = senderKnown && fromId == bossUid;
                boolean fromHr = senderKnown ? confirmedFromHr : unread > 0;
                long tsMs = lastInfo.path("msgTime").asLong(0L);
                if (tsMs <= 0) tsMs = item.path("lastTS").asLong(0L);
                LocalDateTime activityAt = epochToDateTime(tsMs);
                String activityLabel = firstNonBlank(readText(item, "lastTime"),
                        activityAt != null ? activityAt.format(FLEX_DT_MIN) : null);

                boolean filtered = item.path("filtered").asBoolean(false) || item.path("isFiltered").asBoolean(false);
                boolean interview = interviewSet.contains(threadKey)
                        || (!isBlank(encryptBossId) && interviewSet.contains(encryptBossId))
                        || (confirmedFromHr && looksLikeInterviewText(preview));
                int lastMsgType = lastInfo.path("type").asInt(0);
                String cardType = detectReadOnlyCardType(preview, lastMsgType, interview);

                String commStatus;
                if (filtered || (confirmedFromHr && isRejectedProgress(preview))) {
                    commStatus = PlatformCommSyncService.COMM_REJECTED;
                } else if (interview) {
                    commStatus = PlatformCommSyncService.COMM_INTERVIEW_INVITED;
                } else if (unread > 0 || fromHr) {
                    commStatus = PlatformCommSyncService.COMM_REPLIED;
                } else {
                    commStatus = PlatformCommSyncService.COMM_APPLIED;
                }

                String bossDetailUrl = !isBlank(encryptJobId)
                        ? ("https://www.zhipin.com/job_detail/" + encryptJobId.trim() + ".html")
                        : "https://www.zhipin.com/web/geek/chat";

                out.add(new FetchedCommItem(
                        ScoringModels.PLATFORM_BOSS,
                        threadKey,
                        encryptJobId,
                        brandName,
                        jobName,
                        readText(item, "salaryDesc", "salary"),
                        hrName,
                        hrTitle,
                        commStatus,
                        PlatformCommSyncService.commStatusLabel(commStatus),
                        unread,
                        preview,
                        fromHr,
                        activityAt,
                        activityLabel,
                        bossDetailUrl,
                        "BOSS_FRIEND_LIST",
                        cardType
                ));
            }
        } catch (Exception e) {
            log.debug("解析 Boss 联系人列表 JSON 失败: {}", e.getMessage());
        }
        return out;
    }

    private static void collectBossInterviewIds(String json, Set<String> sink) {
        if (isBlank(json) || sink == null) return;
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode list = root.path("zpData").path("friendList");
            if (!list.isArray()) list = root.path("zpData").path("result");
            if (!list.isArray()) return;
            for (JsonNode n : list) {
                String id = readText(n, "encryptBossId", "encryptUid");
                String jobId = readText(n, "encryptJobId");
                if (id != null) sink.add(jobId != null ? jobId + ":" + id : id);
            }
        } catch (Exception ignored) {}
    }

    // ==================== 2. 智联招聘只读同步 ====================

    private FetchedCommBatch fetchZhilianComm(Page page) {
        List<String> feedbackPayloads = new CopyOnWriteArrayList<>();
        List<String> interviewPayloads = new CopyOnWriteArrayList<>();
        List<String> talkPayloads = new CopyOnWriteArrayList<>();
        AtomicInteger reportedUnread = new AtomicInteger(-1);

        page.onResponse((Response resp) -> {
            try {
                if (resp.status() != 200) return;
                String url = resp.url();
                if (!isAllowedDetailUrl(ScoringModels.PLATFORM_ZHILIAN, url)) return;
                if (url.contains("/schedule/feedback")) {
                    captureListPayload(feedbackPayloads, resp.text(), PlaywrightPlatformCommFetcher::zhilianListArray);
                } else if (url.contains("listInterview") || url.contains("/interview/list") || url.contains("/schedule/interview")) {
                    captureListPayload(interviewPayloads, resp.text(), PlaywrightPlatformCommFetcher::zhilianListArray);
                } else if (url.contains("/imV2/getTalkList")) {
                    captureListPayload(talkPayloads, resp.text(), PlaywrightPlatformCommFetcher::zhilianListArray);
                } else if (url.contains("/feedback/notify/countUnread")) {
                    int cnt = readZhilianUnreadCount(resp.text());
                    if (cnt >= 0) reportedUnread.set(cnt);
                }
            } catch (Exception ignored) {}
        });

        page.navigate("https://i.zhaopin.com/schedule", new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        waitUntil(page, () -> !feedbackPayloads.isEmpty() || isZhilianLoginOrVerify(page), 6_000);
        FetchedCommBatch blocked = checkSyncPage(ScoringModels.PLATFORM_ZHILIAN, page);
        if (blocked != null) return blocked;

        // 只读访问消息页列表（绝不点击任何会话项）
        try {
            page.navigate("https://i.zhaopin.com/im", new Page.NavigateOptions()
                    .setTimeout(20_000)
                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
            waitUntil(page, () -> !talkPayloads.isEmpty() || isZhilianLoginOrVerify(page), 5_000);
        } catch (Exception ignored) {}

        blocked = checkSyncPage(ScoringModels.PLATFORM_ZHILIAN, page);
        if (blocked != null) return blocked;

        // 若尚未捕获面试邀请，轻量读取面试日程页
        if (interviewPayloads.isEmpty()) {
            try {
                page.navigate("https://i.zhaopin.com/interview", new Page.NavigateOptions()
                        .setTimeout(15_000)
                        .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                waitUntil(page, () -> !interviewPayloads.isEmpty() || isZhilianLoginOrVerify(page), 3_000);
            } catch (Exception ignored) {}
            blocked = checkSyncPage(ScoringModels.PLATFORM_ZHILIAN, page);
            if (blocked != null) return blocked;
        }

        Map<String, FetchedCommItem> merged = new LinkedHashMap<>();
        for (String payload : feedbackPayloads) {
            for (FetchedCommItem item : parseZhilianFeedbackJson(payload)) {
                mergeItem(merged, item);
            }
        }
        for (String payload : talkPayloads) {
            for (FetchedCommItem item : parseZhilianTalkListJson(payload)) {
                mergeItem(merged, item);
            }
        }
        for (String payload : interviewPayloads) {
            for (FetchedCommItem item : parseZhilianInterviewJson(payload)) {
                mergeItem(merged, item);
            }
        }
        List<String> payloads = new ArrayList<>(feedbackPayloads);
        payloads.addAll(talkPayloads);
        payloads.addAll(interviewPayloads);
        if (merged.isEmpty() && !confirmedEmpty(payloads, PlaywrightPlatformCommFetcher::zhilianListArray)) {
            return missingList(ScoringModels.PLATFORM_ZHILIAN);
        }
        int unreadSum = merged.values().stream().mapToInt(FetchedCommItem::unreadCount).sum();
        return new FetchedCommBatch(ScoringModels.PLATFORM_ZHILIAN, STATUS_SUCCESS,
                "智联招聘同步成功", reportedUnread.get() >= 0 ? reportedUnread.get() : unreadSum, new ArrayList<>(merged.values()));
    }

    public static List<FetchedCommItem> parseZhilianFeedbackJson(String json) {
        List<FetchedCommItem> out = new ArrayList<>();
        if (isBlank(json)) return out;
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode list = zhilianListArray(root);
            if (list == null) return out;
            for (JsonNode item : list) {
                if (item == null || !item.isObject()) continue;
                String jobNumber = readText(item, "jobNumber", "positionNumber", "number", "jobId");
                String companyName = readText(item, "companyName", "orgName");
                String jobName = readText(item, "jobName", "positionName", "title");
                String threadKey = firstNonBlank(jobNumber, buildSyntheticKey("zl", companyName, jobName));
                if (isBlank(threadKey)) continue;

                String statusText = readText(item, "feedbackStatusName", "statusName", "stateText", "feedbackStatus", "status");
                String commStatus = classifyZhilianFeedbackStatus(statusText);
                String timeText = readText(item, "updateTime", "feedbackTime", "deliveryTime", "createTime");
                LocalDateTime activityAt = parseFlexibleDateTime(timeText);
                String jobUrl = !isBlank(jobNumber)
                        ? "https://www.zhaopin.com/jobdetail/" + jobNumber + ".htm"
                        : "https://i.zhaopin.com/schedule";

                out.add(new FetchedCommItem(
                        ScoringModels.PLATFORM_ZHILIAN,
                        threadKey,
                        jobNumber,
                        companyName,
                        jobName,
                        readText(item, "salary60", "salary"),
                        readText(item, "hrName", "staffName"),
                        readText(item, "hrTitle", "hrJob"),
                        commStatus,
                        firstNonBlank(statusText, PlatformCommSyncService.commStatusLabel(commStatus)),
                        0,
                        firstNonBlank(readText(item, "feedbackContent", "remark", "latestMsg"), statusText),
                        PlatformCommSyncService.isStrongProgress(commStatus),
                        activityAt,
                        timeText,
                        jobUrl,
                        "ZHILIAN_FEEDBACK"
                ));
            }
        } catch (Exception e) {
            log.debug("解析智联投递反馈 JSON 失败: {}", e.getMessage());
        }
        return out;
    }

    public static List<FetchedCommItem> parseZhilianInterviewJson(String json) {
        List<FetchedCommItem> out = new ArrayList<>();
        if (isBlank(json)) return out;
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode list = zhilianListArray(root);
            if (list == null) return out;
            for (JsonNode item : list) {
                if (item == null || !item.isObject()) continue;
                String jobNumber = readText(item, "jobNumber", "positionNumber", "number", "jobId");
                String companyName = readText(item, "companyName", "orgName");
                String jobName = readText(item, "jobName", "positionName", "title");
                String threadKey = firstNonBlank(jobNumber, readText(item, "interviewId", "id"),
                        buildSyntheticKey("zl-iv", companyName, jobName));
                if (isBlank(threadKey)) continue;

                String interviewTime = readText(item, "interviewTime", "startTime", "interviewDate");
                String addr = readText(item, "interviewAddress", "address");
                String statusText = readText(item, "interviewStatusName", "statusName", "stateText");
                boolean rejected = isRejectedProgress(statusText);
                String updatedTime = readText(item, "updateTime", "createTime", "inviteTime");
                String preview = (rejected ? statusText : "面试邀请")
                        + (!isBlank(interviewTime) ? " · 时间：" + interviewTime : "")
                        + (!isBlank(addr) ? " · 地点：" + addr : "");
                out.add(new FetchedCommItem(
                        ScoringModels.PLATFORM_ZHILIAN,
                        threadKey,
                        jobNumber,
                        companyName,
                        jobName,
                        readText(item, "salary60", "salary"),
                        readText(item, "hrName", "contactName"),
                        readText(item, "hrTitle"),
                        rejected ? PlatformCommSyncService.COMM_REJECTED : PlatformCommSyncService.COMM_INTERVIEW_INVITED,
                        rejected ? statusText : "邀面试",
                        0,
                        preview,
                        true,
                        parseFlexibleDateTime(updatedTime),
                        updatedTime,
                        jobNumber != null ? "https://www.zhaopin.com/jobdetail/" + jobNumber + ".htm"
                                : "https://i.zhaopin.com/interview",
                        "ZHILIAN_INTERVIEW",
                        rejected ? PlatformCommSyncService.CARD_NONE : PlatformCommSyncService.CARD_INTERVIEW_CARD
                ));
            }
        } catch (Exception e) {
            log.debug("解析智联面试邀请 JSON 失败: {}", e.getMessage());
        }
        return out;
    }

    public static List<FetchedCommItem> parseZhilianTalkListJson(String json) {
        List<FetchedCommItem> out = new ArrayList<>();
        if (isBlank(json)) return out;
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode list = zhilianListArray(root);
            if (list == null) return out;
            for (JsonNode item : list) {
                if (item == null || !item.isObject()) continue;
                String jobNumber = readText(item, "jobNumber", "positionNumber", "number", "jobId");
                String talkId = readText(item, "talkId", "sessionId", "chatId", "id");
                String companyName = readText(item, "companyName", "orgName");
                String jobName = readText(item, "jobName", "positionName", "jobTitle");
                String threadKey = firstNonBlank(jobNumber, talkId, buildSyntheticKey("zl-im", companyName, jobName));
                if (isBlank(threadKey)) continue;

                int unread = Math.max(0, item.path("unreadCount").asInt(item.path("unReadCount").asInt(0)));
                String preview = readText(item, "lastMsg", "lastMessage", "msgContent", "content");
                String senderRole = readText(item, "lastSenderRole", "fromRole");
                boolean confirmedFromHr = senderRole != null ? "HR".equalsIgnoreCase(senderRole)
                        : item.path("isHrLast").asBoolean(false);
                boolean fromHr = senderRole != null || item.path("isHrLast").isBoolean() ? confirmedFromHr : unread > 0;
                String commStatus = progressFromMessage(preview, fromHr, confirmedFromHr);

                String timeText = readText(item, "lastMsgTime", "updateTime", "sendTime");
                LocalDateTime activityAt = item.path("lastMsgTime").isNumber()
                        ? epochToDateTime(item.path("lastMsgTime").asLong(0L))
                        : parseFlexibleDateTime(timeText);

                out.add(new FetchedCommItem(
                        ScoringModels.PLATFORM_ZHILIAN,
                        threadKey,
                        jobNumber,
                        companyName,
                        jobName,
                        readText(item, "salary60", "salary"),
                        readText(item, "hrName", "staffName", "targetName"),
                        readText(item, "hrJob", "hrTitle"),
                        commStatus,
                        PlatformCommSyncService.commStatusLabel(commStatus),
                        unread,
                        preview,
                        fromHr,
                        activityAt,
                        firstNonBlank(timeText, activityAt != null ? activityAt.format(FLEX_DT_MIN) : null),
                        "https://i.zhaopin.com/im",
                        "ZHILIAN_IM",
                        detectReadOnlyCardType(preview, 0, PlatformCommSyncService.COMM_INTERVIEW_INVITED.equals(commStatus))
                ));
            }
        } catch (Exception e) {
            log.debug("解析智联沟通列表 JSON 失败: {}", e.getMessage());
        }
        return out;
    }

    public static int parseZhilianUnreadCountJson(String json) {
        return Math.max(0, readZhilianUnreadCount(json));
    }

    private static int readZhilianUnreadCount(String json) {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!validZhilianResponse(root)) return -1;
            JsonNode d = root.path("data");
            if (d.path("data").isObject()) d = d.path("data");
            if (!(d.hasNonNull("totalCount") || d.hasNonNull("communicationMsgCount")
                    || d.hasNonNull("greetMsgCount") || d.hasNonNull("humanChatCount"))) return -1;
            if (d.hasNonNull("totalCount")) return Math.max(0, d.path("totalCount").asInt(0));
            int sum = d.path("communicationMsgCount").asInt(0)
                    + d.path("greetMsgCount").asInt(0)
                    + d.path("humanChatCount").asInt(0);
            return Math.max(0, sum);
        } catch (Exception ignored) {
            return -1;
        }
    }

    public static String classifyZhilianFeedbackStatus(String text) {
        if (isBlank(text)) return PlatformCommSyncService.COMM_APPLIED;
        String s = text.trim();
        if (isRejectedProgress(s)) return PlatformCommSyncService.COMM_REJECTED;
        if (looksLikeInterviewText(s)) return PlatformCommSyncService.COMM_INTERVIEW_INVITED;
        if (s.contains("回复") || s.contains("沟通")) return PlatformCommSyncService.COMM_REPLIED;
        if (s.contains("意向") || s.contains("兴趣")) return PlatformCommSyncService.COMM_INTERESTED;
        if (s.contains("查看") || s.contains("已读") || s.contains("查阅")) return PlatformCommSyncService.COMM_VIEWED;
        return PlatformCommSyncService.COMM_APPLIED;
    }

    // ==================== 3. 51job 只读同步 ====================

    private FetchedCommBatch fetchJob51Comm(Page page) {
        page.navigate("https://i.51job.com/userset/my_apply.php?type=sh&lang=c", new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        page.waitForTimeout(2000);
        FetchedCommBatch blocked = checkSyncPage(ScoringModels.PLATFORM_JOB51, page);
        if (blocked != null) return blocked;

        List<Map<String, Object>> allRows = extractJob51ApplyRowsFromDom(page);
        if (allRows == null) return missingList(ScoringModels.PLATFORM_JOB51);
        List<Map<String, Object>> interviewRows = List.of();
        try {
            page.navigate("https://i.51job.com/userset/my_apply.php?type=sh&tagType=ms&lang=c", new Page.NavigateOptions()
                    .setTimeout(20_000)
                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
            page.waitForTimeout(1500);
            blocked = checkSyncPage(ScoringModels.PLATFORM_JOB51, page);
            if (blocked != null) return blocked;
            interviewRows = extractJob51ApplyRowsFromDom(page);
        } catch (Exception ignored) {}

        List<FetchedCommItem> items = parseJob51ApplyRows(allRows, interviewRows);
        if (items.isEmpty() && !allRows.isEmpty()) return missingList(ScoringModels.PLATFORM_JOB51);
        int unread = items.stream().mapToInt(FetchedCommItem::unreadCount).sum();
        return new FetchedCommBatch(ScoringModels.PLATFORM_JOB51, STATUS_SUCCESS,
                "51job 同步成功", unread, items);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractJob51ApplyRowsFromDom(Page page) {
        try {
            Object raw = page.evaluate("""
                () => {
                  const rows = [];
                  const seen = new Set();
                  const containers = document.querySelectorAll('.apox .e, .myApply .e, .list .e, table tr, [class*="apply"] [class*="item"]');
                  const pushRow = (el) => {
                    const jobAnchor = el.querySelector('a[href*="jobs.51job.com/"], a[href*="/pc/jobdetail"], a[href*="jobId="]');
                    if (!jobAnchor) return;
                    const href = jobAnchor.getAttribute('href') || '';
                    if (!href || seen.has(href)) return;
                    seen.add(href);
                    const compAnchor = el.querySelector('a[href*="jobs.51job.com/all/co"], .gs a, .cname, [class*="company"]');
                    const salEl = el.querySelector('.xz, .sal, [class*="salary"]');
                    const statusEl = el.querySelector('.st, .state, .status, .rq, [class*="status"]');
                    const timeEl = el.querySelector('.tm, .time, .date, [class*="time"]');
                    rows.push({
                      href,
                      jobName: (jobAnchor.textContent || '').trim(),
                      companyName: (compAnchor?.textContent || '').trim(),
                      salary: (salEl?.textContent || '').trim(),
                      statusText: (statusEl?.textContent || '').trim(),
                      timeText: (timeEl?.textContent || '').trim(),
                      fullText: (el.innerText || '').trim().slice(0, 240)
                    });
                  };
                  containers.forEach(pushRow);
                  const text = document.body?.innerText || '';
                  return rows.length || /暂无(?:投递|申请|面试)记录|还没有申请|没有(?:投递|申请|面试)记录/.test(text)
                    ? rows : null;
                }
                """);
            if (raw instanceof List<?> list) {
                List<Map<String, Object>> out = new ArrayList<>();
                for (Object o : list) {
                    if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
                }
                return out;
            }
        } catch (Exception e) {
            log.debug("提取 51job 我的申请列表 DOM 失败: {}", e.getMessage());
        }
        return null;
    }

    public static List<FetchedCommItem> parseJob51ApplyRows(
            List<Map<String, Object>> allRows,
            List<Map<String, Object>> interviewRows
    ) {
        Map<String, FetchedCommItem> merged = new LinkedHashMap<>();
        if (allRows != null) {
            for (Map<String, Object> row : allRows) {
                FetchedCommItem item = buildJob51Item(row, false);
                if (item != null) mergeItem(merged, item);
            }
        }
        if (interviewRows != null) {
            for (Map<String, Object> row : interviewRows) {
                FetchedCommItem item = buildJob51Item(row, true);
                if (item != null) mergeItem(merged, item);
            }
        }
        return new ArrayList<>(merged.values());
    }

    private static FetchedCommItem buildJob51Item(Map<String, Object> row, boolean fromInterviewTab) {
        if (row == null) return null;
        String href = strVal(row.get("href"));
        String jobName = strVal(row.get("jobName"));
        String companyName = strVal(row.get("companyName"));
        String salary = strVal(row.get("salary"));
        String statusText = strVal(row.get("statusText"));
        String timeText = strVal(row.get("timeText"));
        String fullText = strVal(row.get("fullText"));

        String jobId = extractJob51Id(href);
        String threadKey = firstNonBlank(jobId, buildSyntheticKey("51", companyName, jobName));
        if (isBlank(threadKey)) return null;

        String commStatus = classifyJob51Status(firstNonBlank(statusText, fullText), fromInterviewTab);
        String normalizedHref = firstNonBlank(resolveSingleJobDetailUrl(ScoringModels.PLATFORM_JOB51, href, jobId),
                "https://i.51job.com/userset/my_apply.php?type=sh&lang=c");

        return new FetchedCommItem(
                ScoringModels.PLATFORM_JOB51,
                threadKey,
                jobId,
                companyName,
                jobName,
                salary,
                null,
                null,
                commStatus,
                PlatformCommSyncService.commStatusLabel(commStatus),
                0,
                firstNonBlank(statusText, fromInterviewTab ? "收到前程无忧面试邀请" : "已投递前程无忧岗位"),
                PlatformCommSyncService.isStrongProgress(commStatus),
                parseFlexibleDateTime(timeText),
                timeText,
                normalizedHref,
                fromInterviewTab ? "JOB51_INTERVIEW" : "JOB51_APPLY"
        );
    }

    public static String classifyJob51Status(String text, boolean fromInterviewTab) {
        if (isRejectedProgress(text)) return PlatformCommSyncService.COMM_REJECTED;
        if (fromInterviewTab) return PlatformCommSyncService.COMM_INTERVIEW_INVITED;
        if (isBlank(text)) return PlatformCommSyncService.COMM_APPLIED;
        String s = text.trim();
        if (looksLikeInterviewText(s)) return PlatformCommSyncService.COMM_INTERVIEW_INVITED;
        if (s.contains("感兴趣") || s.contains("意向")) return PlatformCommSyncService.COMM_INTERESTED;
        if (s.contains("回复") || s.contains("沟通")) return PlatformCommSyncService.COMM_REPLIED;
        if (s.contains("查阅") || s.contains("查看") || s.contains("已读")) return PlatformCommSyncService.COMM_VIEWED;
        if (s.contains("不合适") || s.contains("已下线") || s.contains("停止招聘")) return PlatformCommSyncService.COMM_REJECTED;
        return PlatformCommSyncService.COMM_APPLIED;
    }

    // ==================== 4. 猎聘只读同步 ====================

    private FetchedCommBatch fetchLiepinComm(Page page) {
        List<String> payloads = new CopyOnWriteArrayList<>();
        AtomicInteger reportedUnread = new AtomicInteger(-1);

        page.onResponse((Response resp) -> {
            try {
                if (resp.status() != 200) return;
                String url = resp.url();
                if (!isAllowedDetailUrl(ScoringModels.PLATFORM_LIEPIN, url)) return;
                if (url.contains("com.liepin.im.c.chat.unread-count")) {
                    int cnt = readLiepinUnreadCount(resp.text());
                    if (cnt >= 0) reportedUnread.set(cnt);
                } else if (url.contains("com.liepin.imbusiness.superchat.get-home-card")
                        || ((url.contains("api-c.liepin.com") || url.contains("api-im.liepin.com"))
                        && (url.contains("chat") || url.contains("session") || url.contains("conversation")
                        || url.contains("apply") || url.contains("deliver")))) {
                    captureListPayload(payloads, resp.text(), PlaywrightPlatformCommFetcher::liepinListArray);
                }
            } catch (Exception ignored) {}
        });

        page.navigate("https://c.liepin.com/im/", new Page.NavigateOptions()
                .setTimeout(25_000)
                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
        // 首次冷启动时 c.liepin.com 可能先经 passport.liepin.com 做一次短 SSO 跳回，等待其稳定后再判定登录态
        waitUntil(page, () -> !payloads.isEmpty() || isVerificationUrl(ScoringModels.PLATFORM_LIEPIN, safeUrl(page)), 7_000);
        FetchedCommBatch blocked = checkSyncPage(ScoringModels.PLATFORM_LIEPIN, page);
        if (blocked != null) return blocked;

        List<FetchedCommItem> apiItems = payloads.stream().flatMap(payload -> parseLiepinSuperchatJson(payload).stream()).toList();
        // 只读提取猎聘 IM 左侧已渲染会话列表（绝不点击任何会话，不消未读红点）
        List<Map<String, Object>> rows = extractLiepinImRowsFromDom(page);
        List<FetchedCommItem> items = mergeLiepinSources(apiItems, parseLiepinDomConversations(rows));
        if (items.isEmpty() && !(rows != null && rows.isEmpty())
                && !confirmedEmpty(payloads, PlaywrightPlatformCommFetcher::liepinListArray)) {
            return missingList(ScoringModels.PLATFORM_LIEPIN);
        }

        int unreadSum = items.stream().mapToInt(FetchedCommItem::unreadCount).sum();
        return new FetchedCommBatch(ScoringModels.PLATFORM_LIEPIN, STATUS_SUCCESS,
                "猎聘同步成功", reportedUnread.get() >= 0 ? reportedUnread.get() : unreadSum, items);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractLiepinImRowsFromDom(Page page) {
        try {
            Object raw = page.evaluate("""
                () => {
                  const rows = [];
                  const candidates = document.querySelectorAll(
                    '[class*="contact-item"], [class*="session-item"], [class*="chat-item"], [class*="im-list"] li, [class*="conversation-item"]'
                  );
                  candidates.forEach((el, idx) => {
                    if (idx >= 50) return;
                    const text = (el.innerText || '').trim();
                    if (!text || text.length < 2) return;
                    const nameEl = el.querySelector('[class*="name"], [class*="recruiter"], [class*="user"]');
                    const compEl = el.querySelector('[class*="comp"], [class*="company"]');
                    const jobEl = el.querySelector('[class*="job"], [class*="title"]');
                    const msgEl = el.querySelector('[class*="msg"], [class*="content"], [class*="last"], [class*="preview"]');
                    const timeEl = el.querySelector('[class*="time"], [class*="date"]');
                    const badgeEl = el.querySelector('[class*="unread"], [class*="badge"], .ant-badge-count');
                    const linkEl = el.querySelector('a[href*="/job/"]');
                    rows.push({
                      hrName: (nameEl?.textContent || '').trim(),
                      companyName: (compEl?.textContent || '').trim(),
                      jobName: (jobEl?.textContent || '').trim(),
                      preview: (msgEl?.textContent || '').trim(),
                      timeText: (timeEl?.textContent || '').trim(),
                      unreadText: (badgeEl?.textContent || '').trim(),
                      href: linkEl?.getAttribute('href') || '',
                      jobId: el.getAttribute('data-job-id') || el.getAttribute('data-jobid') || '',
                      threadId: el.getAttribute('data-id') || el.getAttribute('data-session-id') || ''
                    });
                  });
                  const text = document.body?.innerText || '';
                  return rows.length || /暂无(?:会话|联系人|聊天记录|沟通记录)|没有(?:会话|聊天记录)/.test(text)
                    ? rows : null;
                }
                """);
            if (raw instanceof List<?> list) {
                List<Map<String, Object>> out = new ArrayList<>();
                for (Object o : list) {
                    if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
                }
                return out;
            }
        } catch (Exception e) {
            log.debug("提取猎聘 IM 左侧列表 DOM 失败: {}", e.getMessage());
        }
        return null;
    }

    public static List<FetchedCommItem> parseLiepinSuperchatJson(String json) {
        List<FetchedCommItem> out = new ArrayList<>();
        if (isBlank(json)) return out;
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode list = liepinListArray(root);
            if (list == null) return out;
            JsonNode data = root.path("data");
            boolean isSuperchatCard = data.path("messageCardVo").isArray();
            for (JsonNode item : list) {
                if (item == null || !item.isObject()) continue;
                String jobId = readText(item, "jobId", "ejobId");
                String imId = readText(item, "imId", "recruiterImId", "sessionId", "conversationId");
                String companyName = readText(item, "compName", "companyName", "ecompName");
                String jobName = readText(item, "jobTitle", "title", "jobName");
                String hrName = readText(item, "recruiterName", "hrName", "userName", "name");
                if (isBlank(jobId) && isBlank(imId) && isBlank(companyName) && isBlank(hrName)) continue;

                String threadKey = firstNonBlank(
                        (!isBlank(imId) && !isBlank(jobId)) ? (imId + ":" + jobId) : null,
                        jobId, imId, buildSyntheticKey("lp", companyName, firstNonBlank(jobName, hrName)));
                if (isBlank(threadKey)) continue;

                int unread = Math.max(0, item.path("unreadCount").asInt(item.path("unreadNum").asInt(0)));
                String preview = readText(item, "lastMsg", "lastMessage", "message", "content", "showText");
                boolean hasExplicitSender = item.has("fromRecruiter") || item.has("isRecruiterLast");
                boolean confirmedFromHr = item.path("fromRecruiter").asBoolean(item.path("isRecruiterLast").asBoolean(false));
                boolean fromHr = hasExplicitSender ? confirmedFromHr : unread > 0 || isSuperchatCard;
                String commStatus = progressFromMessage(preview, fromHr, confirmedFromHr);

                long tsMs = item.path("lastMsgTime").asLong(item.path("updateTime").asLong(0L));
                LocalDateTime activityAt = tsMs > 0 ? epochToDateTime(tsMs) : parseFlexibleDateTime(readText(item, "timeText", "lastTime"));

                String liepinUrl = !isBlank(jobId)
                        ? ("https://www.liepin.com/job/" + jobId.trim() + ".shtml")
                        : "https://c.liepin.com/im/";

                out.add(new FetchedCommItem(
                        ScoringModels.PLATFORM_LIEPIN,
                        threadKey,
                        jobId,
                        companyName,
                        jobName,
                        readText(item, "salary", "salaryShow"),
                        hrName,
                        readText(item, "recruiterTitle", "hrTitle"),
                        commStatus,
                        PlatformCommSyncService.commStatusLabel(commStatus),
                        unread,
                        preview,
                        fromHr,
                        activityAt,
                        firstNonBlank(readText(item, "timeText", "lastTime"),
                                activityAt != null ? activityAt.format(FLEX_DT_MIN) : null),
                        liepinUrl,
                        "LIEPIN_IM",
                        detectReadOnlyCardType(preview, 0, PlatformCommSyncService.COMM_INTERVIEW_INVITED.equals(commStatus))
                ));
            }
        } catch (Exception e) {
            log.debug("解析猎聘 IM JSON 失败: {}", e.getMessage());
        }
        return out;
    }

    public static List<FetchedCommItem> parseLiepinDomConversations(List<Map<String, Object>> rows) {
        List<FetchedCommItem> out = new ArrayList<>();
        if (rows == null) return out;
        for (Map<String, Object> row : rows) {
            if (row == null) continue;
            String hrName = strVal(row.get("hrName"));
            String companyName = strVal(row.get("companyName"));
            String jobName = strVal(row.get("jobName"));
            String preview = strVal(row.get("preview"));
            String timeText = strVal(row.get("timeText"));
            String href = strVal(row.get("href"));
            String jobId = firstNonBlank(strVal(row.get("jobId")), extractLiepinJobId(href));
            String threadId = strVal(row.get("threadId"));

            if (isBlank(hrName) && isBlank(companyName) && isBlank(jobName)) continue;
            String threadKey = firstNonBlank(threadId != null && jobId != null ? threadId + ":" + jobId : null,
                    jobId, threadId,
                    buildSyntheticKey("lp-dom", firstNonBlank(companyName, hrName), firstNonBlank(jobName, hrName)));
            if (isBlank(threadKey)) continue;

            int unread = parsePositiveInt(strVal(row.get("unreadText")));
            boolean fromHr = unread > 0;
            String commStatus = progressFromMessage(preview, fromHr, false);

            String liepinDomUrl = !isBlank(jobId)
                    ? ("https://www.liepin.com/job/" + jobId.trim() + ".shtml")
                    : "https://c.liepin.com/im/";

            out.add(new FetchedCommItem(
                    ScoringModels.PLATFORM_LIEPIN,
                    threadKey,
                    jobId,
                    companyName,
                    jobName,
                    null,
                    hrName,
                    null,
                    commStatus,
                    PlatformCommSyncService.commStatusLabel(commStatus),
                    unread,
                    preview,
                    fromHr,
                    parseFlexibleDateTime(timeText),
                    timeText,
                    liepinDomUrl,
                    "LIEPIN_IM_DOM",
                    detectReadOnlyCardType(preview, 0, PlatformCommSyncService.COMM_INTERVIEW_INVITED.equals(commStatus))
            ));
        }
        return out;
    }

    public static int parseLiepinUnreadCountJson(String json) {
        return Math.max(0, readLiepinUnreadCount(json));
    }

    private static int readLiepinUnreadCount(String json) {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.path("flag").asInt(0) != 1) return -1;
            return root.path("data").path("count").asInt(-1);
        } catch (Exception ignored) {
            return -1;
        }
    }

    // ==================== 辅助方法 ====================

    private static JsonNode bossFriendArray(JsonNode root) {
        if (root.path("code").asInt(-1) != 0) return null;
        JsonNode data = root.path("zpData");
        return firstArray(data.path("result"), data.path("friendList"));
    }

    private static boolean validZhilianResponse(JsonNode root) {
        int code = root.path("code").asInt(-1);
        return root.path("success").asBoolean(true) && (!root.has("code") || code == 0 || code == 200);
    }

    private static JsonNode zhilianListArray(JsonNode root) {
        if (!validZhilianResponse(root)) return null;
        JsonNode data = root.path("data");
        return firstArray(data.path("list"), data.path("data").path("list"), data.path("data"), data);
    }

    private static JsonNode liepinListArray(JsonNode root) {
        if (!root.path("success").asBoolean(true) || (root.has("flag") && root.path("flag").asInt(0) != 1)) return null;
        JsonNode data = root.path("data");
        return firstArray(data.path("messageCardVo"), data.path("list"), data.path("sessionList"), data.path("conversations"), data);
    }

    private static JsonNode readListArray(String payload, Function<JsonNode, JsonNode> readArray) {
        if (isBlank(payload)) return null;
        try {
            JsonNode root = MAPPER.readTree(payload);
            return root != null ? readArray.apply(root) : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void captureListPayload(List<String> payloads, String payload, Function<JsonNode, JsonNode> readArray) {
        if (readListArray(payload, readArray) != null) payloads.add(payload);
    }

    private static boolean confirmedEmpty(List<String> payloads, Function<JsonNode, JsonNode> readArray) {
        return !payloads.isEmpty() && payloads.stream().allMatch(payload -> {
            JsonNode array = readListArray(payload, readArray);
            return array != null && array.isEmpty();
        });
    }

    private static FetchedCommBatch missingList(String platform) {
        return FetchedCommBatch.error(platform, "未能读取" + ScoringModels.platformLabel(platform) + "进展列表，已保留上次同步结果");
    }

    public static List<FetchedCommItem> mergeLiepinSources(List<FetchedCommItem> apiItems, List<FetchedCommItem> domItems) {
        Map<String, FetchedCommItem> merged = new LinkedHashMap<>();
        for (FetchedCommItem item : apiItems) mergeItem(merged, item);
        for (FetchedCommItem item : domItems) {
            String key = item.externalThreadKey();
            String jobId = item.externalJobKey();
            if (!merged.containsKey(key) && !isBlank(jobId)) {
                List<FetchedCommItem> candidates = merged.values().stream()
                        .filter(candidate -> jobId.equals(candidate.externalJobKey()))
                        .filter(candidate -> key.equals(jobId) || candidate.externalThreadKey().equals(jobId))
                        .filter(candidate -> isBlank(candidate.hrName()) || isBlank(item.hrName())
                                || candidate.hrName().equals(item.hrName()))
                        .toList();
                if (candidates.size() == 1) {
                    mergeItem(merged, candidates.get(0).externalThreadKey(), item);
                    continue;
                }
            }
            mergeItem(merged, item);
        }
        return new ArrayList<>(merged.values());
    }

    private static void mergeItem(Map<String, FetchedCommItem> sink, FetchedCommItem incoming) {
        if (incoming == null || isBlank(incoming.externalThreadKey())) return;
        mergeItem(sink, incoming.externalThreadKey().trim(), incoming);
    }

    private static void mergeItem(Map<String, FetchedCommItem> sink, String key, FetchedCommItem incoming) {
        FetchedCommItem prev = sink.get(key);
        if (prev == null) {
            sink.put(key, incoming);
            return;
        }
        boolean keepIncomingStatus = PlatformCommSyncService.commStatusRank(incoming.commStatus())
                >= PlatformCommSyncService.commStatusRank(prev.commStatus());
        String status = keepIncomingStatus ? incoming.commStatus() : prev.commStatus();
        String statusLabel = keepIncomingStatus ? incoming.commStatusLabel() : prev.commStatusLabel();
        boolean incomingIsLater = incoming.lastActivityAt() != null
                && (prev.lastActivityAt() == null || incoming.lastActivityAt().isAfter(prev.lastActivityAt()));
        FetchedCommItem latest = incomingIsLater || (prev.lastActivityAt() == null && isBlank(prev.lastMessagePreview()))
                ? incoming : prev;
        String jobKey = firstNonBlank(incoming.externalJobKey(), prev.externalJobKey());
        String url = firstNonBlank(resolveSingleJobDetailUrl(prev.platform(), incoming.externalUrl(), jobKey),
                resolveSingleJobDetailUrl(prev.platform(), prev.externalUrl(), jobKey),
                incoming.externalUrl(), prev.externalUrl());
        String source = "ZHILIAN_FEEDBACK".equals(prev.rawSource()) || "ZHILIAN_FEEDBACK".equals(incoming.rawSource())
                ? "ZHILIAN_FEEDBACK" : latest.rawSource();
        String mergedCardType = PlatformCommSyncService.pickHigherPriorityCardType(prev.cardType(), incoming.cardType());
        sink.put(key, new FetchedCommItem(
                prev.platform(),
                key,
                jobKey,
                firstNonBlank(incoming.companyName(), prev.companyName()),
                firstNonBlank(incoming.jobName(), prev.jobName()),
                firstNonBlank(incoming.salaryText(), prev.salaryText()),
                firstNonBlank(incoming.hrName(), prev.hrName()),
                firstNonBlank(incoming.hrTitle(), prev.hrTitle()),
                status,
                statusLabel,
                Math.max(prev.unreadCount(), incoming.unreadCount()),
                latest.lastMessagePreview(),
                latest.lastMessageFromHr(),
                latest.lastActivityAt(),
                latest.lastActivityLabel(),
                url,
                source,
                mergedCardType
        ));
    }

    /**
     * M4（Issue #4 列表只读版）：仅依据已拦截的列表摘要与消息类型识别卡片事件，严禁点击聊天会话。
     */
    public static String detectReadOnlyCardType(String preview, int bossMsgType, boolean isInterview) {
        if (isInterview) {
            return PlatformCommSyncService.CARD_INTERVIEW_CARD;
        }
        String text = preview != null ? preview.trim() : "";
        if (!text.isEmpty()) {
            if (CARD_INTERVIEW_PATTERN.matcher(text).find()) {
                return PlatformCommSyncService.CARD_INTERVIEW_CARD;
            }
            if (CARD_EXCHANGE_CONTACT_PATTERN.matcher(text).find()) {
                return PlatformCommSyncService.CARD_EXCHANGE_CONTACT;
            }
            if (CARD_RESUME_REQUEST_PATTERN.matcher(text).find()) {
                return PlatformCommSyncService.CARD_RESUME_REQUEST;
            }
        }
        if (bossMsgType == 8) {
            return PlatformCommSyncService.CARD_INTERVIEW_CARD;
        }
        return PlatformCommSyncService.CARD_NONE;
    }

    private static void waitUntil(Page page, java.util.function.BooleanSupplier condition, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return;
            page.waitForTimeout(250);
        }
    }

    private static boolean isBossLoginOrVerify(Page page) {
        return isBossLoginOrVerifyUrl(safeUrl(page));
    }

    private static boolean isZhilianLoginOrVerify(Page page) {
        return isZhilianLoginOrVerifyUrl(safeUrl(page));
    }

    private static boolean isJob51LoginOrVerify(Page page) {
        return isJob51LoginOrVerifyUrl(safeUrl(page)) || hasVisibleJob51Verification(page);
    }

    private static boolean isLiepinLoginOrVerify(Page page) {
        return isLiepinLoginOrVerifyUrl(safeUrl(page));
    }

    public static boolean isBossLoginOrVerifyUrl(String rawUrl) {
        URI uri = parseUri(rawUrl);
        if (uri == null) return false;
        String host = lower(uri.getHost());
        String path = lower(uri.getPath());
        if (!(host.equals("zhipin.com") || host.endsWith(".zhipin.com"))) return false;
        return path.startsWith("/web/user/") || isVerificationUrl(ScoringModels.PLATFORM_BOSS, rawUrl);
    }

    public static boolean isZhilianLoginOrVerifyUrl(String rawUrl) {
        URI uri = parseUri(rawUrl);
        if (uri == null) return false;
        String host = lower(uri.getHost());
        String path = lower(uri.getPath());
        if (host.equals("passport.zhaopin.com") || host.equals("login.zhaopin.com")) return true;
        return (host.equals("zhaopin.com") || host.endsWith(".zhaopin.com"))
                && (path.equals("/login") || path.startsWith("/login/") || isVerificationUrl(ScoringModels.PLATFORM_ZHILIAN, rawUrl));
    }

    public static boolean isJob51LoginOrVerifyUrl(String rawUrl) {
        URI uri = parseUri(rawUrl);
        if (uri == null) return false;
        String host = lower(uri.getHost());
        String path = lower(uri.getPath());
        if (host.equals("login.51job.com")) return true;
        return (host.equals("51job.com") || host.endsWith(".51job.com"))
                && (path.equals("/login") || path.startsWith("/login/") || path.contains("/login.php")
                || path.startsWith("/signin") || isVerificationUrl(ScoringModels.PLATFORM_JOB51, rawUrl));
    }

    public static boolean isLiepinLoginOrVerifyUrl(String rawUrl) {
        URI uri = parseUri(rawUrl);
        if (uri == null) return false;
        String host = lower(uri.getHost());
        String path = lower(uri.getPath());
        if (host.equals("passport.liepin.com") || host.equals("safe.liepin.com")) return true;
        return (host.equals("liepin.com") || host.endsWith(".liepin.com"))
                && (path.equals("/login") || path.startsWith("/login/") || isVerificationUrl(ScoringModels.PLATFORM_LIEPIN, rawUrl));
    }

    private static boolean isVerificationUrl(String platform, String url) {
        if (!isAllowedDetailUrl(platform, url)) return false;
        URI uri = parseUri(url);
        String path = lower(uri.getPath());
        return path.contains("/verify") || path.contains("captcha") || path.contains("security-check")
                || path.startsWith("/web/passport/zp/security") || path.contains("/waf")
                || "safe.liepin.com".equals(lower(uri.getHost()));
    }

    private static boolean hasVisibleJob51Verification(Page page) {
        try {
            return page.locator("p.waf-nc-title:visible, #nc_1_n1z:visible").count() > 0;
        } catch (Exception ignored) {
            return false;
        }
    }

    private FetchedJobDetail checkDetailPage(String platform, Page page) {
        String url = safeUrl(page);
        if (!isAllowedDetailUrl(platform, url)) return null;
        boolean verification = isVerificationUrl(platform, url)
                || (ScoringModels.PLATFORM_JOB51.equals(platform) && hasVisibleJob51Verification(page));
        if (!verification) {
            try {
                verification = page.locator(".geetest_panel:visible, .nc-container:visible, "
                        + "[class*='captcha-modal']:visible, iframe[src*='captcha']:visible, iframe[src*='turing']:visible")
                        .count() > 0;
            } catch (Exception ignored) {}
        }
        String label = ScoringModels.platformLabel(platform);
        if (verification) {
            if (platformRiskCooldown != null) platformRiskCooldown.recordPause(platform, Instant.now());
            return FetchedJobDetail.riskPaused(label + "详情页需要安全验证，已暂停保护账号");
        }
        boolean login = switch (platform) {
            case ScoringModels.PLATFORM_BOSS -> isBossLoginOrVerifyUrl(url);
            case ScoringModels.PLATFORM_ZHILIAN -> isZhilianLoginOrVerifyUrl(url);
            case ScoringModels.PLATFORM_LIEPIN -> isLiepinLoginOrVerifyUrl(url);
            case ScoringModels.PLATFORM_JOB51 -> isJob51LoginOrVerifyUrl(url);
            default -> false;
        };
        return login ? FetchedJobDetail.notLoggedIn(label + "登录态已失效，请重新登录后再试") : null;
    }

    private static FetchedCommBatch checkSyncPage(String platform, Page page) {
        String url = safeUrl(page);
        String label = ScoringModels.platformLabel(platform);
        if (!isAllowedDetailUrl(platform, url)) return missingList(platform);
        if (isVerificationUrl(platform, url) || (ScoringModels.PLATFORM_JOB51.equals(platform) && hasVisibleJob51Verification(page))) {
            return FetchedCommBatch.riskPaused(platform, label + "需要安全验证，请完成验证后再同步");
        }
        boolean needsLogin = switch (platform) {
            case ScoringModels.PLATFORM_BOSS -> isBossLoginOrVerifyUrl(url);
            case ScoringModels.PLATFORM_ZHILIAN -> isZhilianLoginOrVerifyUrl(url);
            case ScoringModels.PLATFORM_LIEPIN -> isLiepinLoginOrVerifyUrl(url);
            case ScoringModels.PLATFORM_JOB51 -> isJob51LoginOrVerifyUrl(url);
            default -> false;
        };
        return needsLogin ? FetchedCommBatch.skippedNotLoggedIn(platform, label + "登录已失效，请重新登录后再同步") : null;
    }

    private static URI parseUri(String rawUrl) {
        if (isBlank(rawUrl)) return null;
        try {
            return URI.create(rawUrl.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String safeUrl(Page page) {
        try {
            return page != null && page.url() != null ? page.url() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String toManagerPlatformKey(String platform) {
        String norm = ScoringModels.normalizePlatform(platform);
        return ScoringModels.PLATFORM_JOB51.equals(norm) ? "51job" : norm;
    }

    private static boolean isRejectedProgress(String text) {
        return !isBlank(text) && (text.contains("未通过") || text.contains("不通过")
                || text.contains("不合适") || text.contains("未录用") || text.contains("已拒绝")
                || text.equals("拒绝") || text.contains("已结束") || text.contains("取消面试")
                || text.contains("面试取消") || text.contains("已取消"));
    }

    private static String progressFromMessage(String text, boolean fromHr, boolean confirmedFromHr) {
        if (confirmedFromHr && isRejectedProgress(text)) return PlatformCommSyncService.COMM_REJECTED;
        if (confirmedFromHr && looksLikeInterviewText(text)) return PlatformCommSyncService.COMM_INTERVIEW_INVITED;
        return fromHr ? PlatformCommSyncService.COMM_REPLIED : PlatformCommSyncService.COMM_APPLIED;
    }

    private static boolean looksLikeInterviewText(String text) {
        if (isBlank(text)) return false;
        if (isRejectedProgress(text) || text.contains("暂无面试") || text.contains("?") || text.contains("？")
                || text.contains("是否") || text.contains("能否") || text.contains("可否")
                || text.matches("(?s).*吗[\\s。!！]*$")) {
            return false;
        }
        return text.contains("面试邀请") || text.contains("邀请你参加面试") || text.contains("邀请您参加面试")
                || text.contains("邀请面试") || text.contains("邀面试") || text.contains("面试邀约")
                || text.contains("待面试") || text.contains("已接受面试") || text.contains("安排面试")
                || text.contains("约面试") || text.contains("线上面试") || text.contains("视频面试")
                || text.contains("现场面试") || text.contains("电话面试")
                || text.contains("安排一面") || text.contains("安排初试") || text.contains("安排复试")
                || (text.contains("安排") && text.contains("一面"));
    }

    private static String extractJob51Id(String href) {
        if (isBlank(href)) return null;
        Matcher m1 = JOB51_ID_HTML.matcher(href);
        if (m1.find()) return m1.group(1);
        Matcher m2 = JOB51_ID_PARAM.matcher(href);
        if (m2.find()) return m2.group(1);
        return null;
    }

    private static String extractLiepinJobId(String href) {
        if (isBlank(href)) return null;
        Matcher m = LIEPIN_JOB_ID.matcher(href);
        return m.find() ? m.group(1) : null;
    }

    private static JsonNode firstArray(JsonNode... candidates) {
        for (JsonNode n : candidates) {
            if (n != null && n.isArray()) return n;
        }
        return null;
    }

    private static String readText(JsonNode node, String... keys) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        for (String k : keys) {
            JsonNode v = node.path(k);
            if (!v.isMissingNode() && !v.isNull()) {
                String s = v.asText(null);
                if (s != null && !s.isBlank() && !"null".equalsIgnoreCase(s)) return s.trim();
            }
        }
        return null;
    }

    private static LocalDateTime epochToDateTime(long ts) {
        if (ts <= 0) return null;
        long ms = ts < 100_000_000_000L ? ts * 1000L : ts;
        try {
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static LocalDateTime parseFlexibleDateTime(String raw) {
        if (isBlank(raw)) return null;
        String s = raw.trim().replace('T', ' ');
        try {
            if (s.matches("\\d{10,13}")) return epochToDateTime(Long.parseLong(s));
            if (s.length() >= 19) return LocalDateTime.parse(s.substring(0, 19), FLEX_DT);
            if (s.length() >= 16) return LocalDateTime.parse(s.substring(0, 16), FLEX_DT_MIN);
            if (s.matches("\\d{4}-\\d{2}-\\d{2}")) return LocalDateTime.parse(s + " 00:00", FLEX_DT_MIN);
        } catch (Exception ignored) {}
        return null;
    }

    private static int parsePositiveInt(String raw) {
        if (isBlank(raw)) return 0;
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0;
        try {
            return Math.max(0, Integer.parseInt(digits));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String buildSyntheticKey(String prefix, String a, String b) {
        String sa = a != null ? a.trim() : "";
        String sb = b != null ? b.trim() : "";
        if (sa.isEmpty() && sb.isEmpty()) return null;
        return prefix + ":" + sa + "|" + sb;
    }

    private static String strVal(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() || "null".equalsIgnoreCase(s) ? null : s;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!isBlank(v)) return v.trim();
        }
        return null;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
