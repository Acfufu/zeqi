package com.zeqi.worker.wpin;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitUntilState;
import com.zeqi.application.scoring.dto.ScoringModels;
import com.zeqi.application.scoring.service.JobTrackService;
import com.zeqi.application.scoring.service.OverseasLocationCatalog;
import com.zeqi.application.scoring.service.OverseasRiskTagDetector;
import com.zeqi.application.scoring.service.PreScreenScoringService;
import com.zeqi.application.scoring.service.PreferenceProfileService;
import com.zeqi.application.service.BossService;
import com.zeqi.application.service.PlatformRiskCooldown;
import com.zeqi.application.wpin.dto.WpinModels.WpinConfigDto;
import com.zeqi.application.wpin.entity.WpinJobEntity;
import com.zeqi.application.wpin.service.WpinService;
import com.zeqi.worker.dto.JobProgressMessage;
import com.zeqi.worker.manager.PlaywrightManager;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M6：外聘网（https://www.wpinjobs.com）免登录受控浏览器采集器。
 * <p>
 * 严格遵循反风控与合规边界：
 * 1. 全程免登录，严禁介入商业平台登录态、站内聊天或期望同步；
 * 2. 列表页分页提取基础卡片（74CMS/ThinkPHP SSR `J_jobsList`），老岗已有完整 JD 时仅做列表层观测刷新（0 详情点击，不改 updated_at）；
 * 3. 详情页严格遵守单轮预算（默认 15）与每日预算（默认 60），间隔随机停顿；
 * 4. 检测到阿里云 WAF 滑块验证（AliyunCaptcha / CF_APP_WAF / 访问验证）立即暂停并引导人工在受控浏览器完成验证，绝不尝试绕过 CAPTCHA。
 */
@Slf4j
@Component
public class WpinCollector {

    public static final String BASE_URL = "https://www.wpinjobs.com";
    public static final String LIST_URL_TEMPLATE = BASE_URL + "/home/jobs/jobs_list.htm";
    private static final int MAX_LIST_PAGES_PER_KEYWORD = 3;

    private static final Pattern JOB_LINK_PATTERN = Pattern.compile(
            "(?:https?://www\\.wpinjobs\\.com)?(/jobs/jobs-show-(\\d+)-\\.htm)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern JOB_BLOCK_SPLIT_PATTERN = Pattern.compile(
            "(?i)<div[^>]*class=\"[^\"]*(?:J_jobsList|jobs_list_item|job-item)[^\"]*\"[^>]*>"
    );
    private static final Pattern ALIYUN_WAF_PATTERN = Pattern.compile(
            "(?i)AliyunCaptcha|CF_APP_WAF|aliyun-waf|nc_1_n1z|captcha-verify|访问验证|滑动验证|请完成安全验证|请按住滑块"
    );
    private static final String SALARY_AMOUNT = "\\d+(?:,\\d{3})*(?:\\.\\d+)?";
    private static final String SALARY_RANGE = SALARY_AMOUNT + "(?:\\s*[Kk万千元]?\\s*[-~～至]\\s*" + SALARY_AMOUNT + ")?";
    private static final String SALARY_CURRENCY = "(?:[A-Za-z]{3}|US\\$|HK\\$|[SAC]\\$|[$€£¥￥])";
    private static final String SALARY_UNIT = "(?:[Kk](?![a-zA-Z])|万(?:元)?|千(?:元)?|美元|美金|欧元|新币|港币|迪拉姆|元|[/每][月年])";
    private static final Pattern SALARY_TEXT_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9])" + SALARY_CURRENCY + "\\s*" + SALARY_RANGE + "\\s*[Kk]?"
                    + "|" + SALARY_RANGE + "\\s*(?:" + SALARY_UNIT + "|\\b[A-Za-z]{3}\\b)"
                    + "(?:\\s*(?:以上|起|\\+))?(?:\\s*[/每][月年])?|面议"
    );
    private static final Pattern EXPERIENCE_PATTERN = Pattern.compile(
            "经验不限|不限经验|应届生|\\d+\\s*[-~至]?\\s*\\d*\\s*年(?:以上)?(?:经验)?"
    );
    private static final Pattern DEGREE_PATTERN = Pattern.compile(
            "学历不限|不限学历|博士|硕士|研究生|本科|大专|专科|高中|中专|职高"
    );

    private static final List<String> WELFARE_KEYWORDS = List.of(
            "包吃住", "包食宿", "包住", "包吃", "提供住宿", "往返机票", "机票报销",
            "境外保险", "海外保险", "商业保险", "五险一金", "国内社保", "驻外补贴",
            "海外补贴", "高温补贴", "带薪回国休假", "带薪年假", "年终奖", "探亲假", "正规工签"
    );
    private static final List<String> VISA_KEYWORDS = List.of(
            "办理工作签", "正规工签", "公司办签", "提供工作签证", "工作签证", "工签", "商务签转工签", "签证报销"
    );

    @Autowired(required = false)
    private PlaywrightManager playwrightManager;

    @Autowired(required = false)
    private WpinService wpinService;

    @Autowired(required = false)
    private PlatformRiskCooldown platformRiskCooldown;

    @Autowired(required = false)
    private PreScreenScoringService preScreenScoringService;

    @Autowired(required = false)
    private PreferenceProfileService preferenceProfileService;

    @Autowired(required = false)
    private JobTrackService jobTrackService;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WpinCardDraft {
        private String externalJobId;
        private String jobName;
        private String companyName;
        private String salary;
        private String location;
        private String countryRegion;
        private String experience;
        private String degree;
        private String publishedAt;
        private String sourceUrl;
        @Builder.Default
        private List<String> welfareTags = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WpinDetailDraft {
        private String jobDescription;
        private String salary;
        private String location;
        private String countryRegion;
        private String experience;
        private String degree;
        private String industry;
        private String companyScale;
        private String companyAddress;
        private String visaSupport;
        @Builder.Default
        private List<String> welfareTags = new ArrayList<>();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CollectionResult {
        private int scannedCount;
        private int newJobCount;
        private int detailFetchedCount;
        private boolean riskPaused;
        private String riskVerifyUrl;
        private String summaryMessage;
    }

    /**
     * 阿里云 WAF / 滑块页面判定（纯只读检测，绝不尝试自动破解或绕过 CAPTCHA）。
     */
    public static boolean isAliyunWafOrSliderPage(String url, String title, String html) {
        String combined = (url != null ? url : "") + "\n" + (title != null ? title : "") + "\n"
                + (html != null ? html.substring(0, Math.min(html.length(), 12000)) : "");
        return ALIYUN_WAF_PATTERN.matcher(combined).find();
    }

    /**
     * 解析外聘网 74CMS / ThinkPHP 列表页 HTML，提取基础岗位卡片（纯 Java 无外部 HTML 解析依赖）。
     */
    public static List<WpinCardDraft> parseListPageHtml(String html) {
        if (html == null || html.isBlank()) return List.of();
        Map<String, WpinCardDraft> dedup = new LinkedHashMap<>();

        // 策略 1：按 J_jobsList 卡片块切分，结构化提取标题/公司/薪资/地区/经验/学历
        String[] blocks = JOB_BLOCK_SPLIT_PATTERN.split(html);
        if (blocks.length > 1) {
            for (int i = 1; i < blocks.length; i++) {
                String block = blocks[i];
                if (block.length() > 6000) block = block.substring(0, 6000);
                WpinCardDraft card = parseSingleListBlock(block);
                if (card != null && isNonBlank(card.getExternalJobId())) {
                    dedup.putIfAbsent(card.getExternalJobId(), card);
                }
            }
        }

        // 策略 2：若页面改版导致 class 名变化，按 /jobs/jobs-show-{id}-.htm 链接上下文兜底提取
        if (dedup.isEmpty()) {
            Matcher m = JOB_LINK_PATTERN.matcher(html);
            while (m.find()) {
                String rel = m.group(1);
                String jid = m.group(2);
                if (dedup.containsKey(jid)) continue;
                int start = Math.max(0, m.start() - 200);
                int end = Math.min(html.length(), m.end() + 1400);
                String slice = html.substring(start, end);
                WpinCardDraft card = parseSingleListBlock(slice);
                if (card != null) {
                    if (!isNonBlank(card.getExternalJobId())) card.setExternalJobId(jid);
                    if (!isNonBlank(card.getSourceUrl())) card.setSourceUrl(BASE_URL + rel);
                    dedup.put(jid, card);
                }
            }
        }
        return new ArrayList<>(dedup.values());
    }

    private static WpinCardDraft parseSingleListBlock(String block) {
        Matcher linkMatcher = JOB_LINK_PATTERN.matcher(block);
        if (!linkMatcher.find()) return null;
        String relPath = linkMatcher.group(1);
        String jid = linkMatcher.group(2);
        String sourceUrl = BASE_URL + relPath;

        String jobName = firstMatchGroup(block,
                "(?is)<a[^>]*href=\"[^\"]*jobs-show-" + Pattern.quote(jid) + "-\\.htm[^\"]*\"[^>]*>(.*?)</a>");
        jobName = cleanText(jobName);
        if (!isNonBlank(jobName)) return null;

        String companyName = cleanText(firstMatchGroup(block,
                "(?is)<a[^>]*href=\"[^\"]*company-show-\\d+-\\.htm[^\"]*\"[^>]*>(.*?)</a>",
                "(?is)<(?:div|span|p)[^>]*class=\"[^\"]*(?:td-j-c|company|comp-name)[^\"]*\"[^>]*>(.*?)</(?:div|span|p)>"));
        String salary = cleanText(firstMatchGroup(block,
                "(?is)<(?:div|span|p)[^>]*class=\"[^\"]*(?:td-j-w|wage|salary)[^\"]*\"[^>]*>(.*?)</(?:div|span|p)>"));
        String location = cleanText(firstMatchGroup(block,
                "(?is)<(?:div|span|p)[^>]*class=\"[^\"]*(?:td-j-d|district|area|city|loc)[^\"]*\"[^>]*>(.*?)</(?:div|span|p)>"));
        String publishedAt = cleanText(firstMatchGroup(block,
                "(?is)<(?:div|span|p)[^>]*class=\"[^\"]*(?:td-j-t|time|date)[^\"]*\"[^>]*>(.*?)</(?:div|span|p)>"));

        String plain = cleanText(block);
        if (!isNonBlank(salary)) {
            salary = findSalary(plain);
        }
        String exp = matchFirst(EXPERIENCE_PATTERN, plain);
        String deg = matchFirst(DEGREE_PATTERN, plain);
        String region = OverseasLocationCatalog.extractRegionLabel(location, plain);
        if (!isNonBlank(location) && isNonBlank(region)) {
            location = region;
        }
        List<String> welfares = extractKeywords(plain, WELFARE_KEYWORDS);

        return WpinCardDraft.builder()
                .externalJobId(jid)
                .jobName(jobName)
                .companyName(companyName)
                .salary(salary)
                .location(location)
                .countryRegion(region != null ? region : location)
                .experience(exp)
                .degree(deg)
                .publishedAt(publishedAt)
                .sourceUrl(sourceUrl)
                .welfareTags(welfares)
                .build();
    }

    /**
     * 解析外聘网详情页 HTML，提取完整 JD、签证支持、包食宿/保险福利与海外地区。
     */
    public static WpinDetailDraft parseDetailPageHtml(String html, String url) {
        if (html == null || html.isBlank()) return WpinDetailDraft.builder().build();

        String descHtml = firstMatchGroup(html,
                "(?is)<div[^>]*class=\"[^\"]*(?:describe_txt|job_desc|jobs_content|txt|detail-content)[^\"]*\"[^>]*>(.*?)</div>",
                "(?is)<section[^>]*class=\"[^\"]*(?:job-desc|detail)[^\"]*\"[^>]*>(.*?)</section>");
        String desc = cleanMultilineText(descHtml);
        String plain = cleanText(html);
        if (!isNonBlank(desc) || desc.length() < 20) {
            // 兜底提取「职位描述/岗位职责」附近正文
            Matcher m = Pattern.compile("(?:职位描述|岗位职责|任职要求)[：:\\s]*(.{30,2200})").matcher(plain);
            if (m.find()) {
                desc = m.group(1).trim();
            }
        }

        String salary = cleanText(firstMatchGroup(html,
                "(?is)<(?:div|span|p)[^>]*class=\"[^\"]*(?:wage|salary)[^\"]*\"[^>]*>(.*?)</(?:div|span|p)>"));
        if (!isRecognizedSalary(salary)) salary = findSalary(plain);

        String location = cleanText(firstMatchGroup(html,
                "(?is)(?:工作地点|工作国家|驻外地点)[：:\\s]*</[^>]+>\\s*<[^>]+>(.*?)</",
                "(?is)(?:工作地点|工作国家|驻外地点)[：:\\s]*([^\\n<|]{2,40})"));
        String industry = cleanText(firstMatchGroup(html,
                "(?is)(?:所属行业|行业)[：:\\s]*</[^>]+>\\s*<[^>]+>(.*?)</",
                "(?is)(?:所属行业)[：:\\s]*([^\\n<|]{2,30})"));
        String scale = cleanText(firstMatchGroup(html,
                "(?is)(?:公司规模|规模)[：:\\s]*</[^>]+>\\s*<[^>]+>(.*?)</",
                "(?is)(?:公司规模)[：:\\s]*([^\\n<|]{2,25})"));
        String addr = cleanText(firstMatchGroup(html,
                "(?is)(?:上班地址|工作地址|公司地址)[：:\\s]*</[^>]+>\\s*<[^>]+>(.*?)</",
                "(?is)(?:上班地址|工作地址)[：:\\s]*([^\\n<|]{3,80})"));

        String region = OverseasLocationCatalog.extractRegionLabel(location, addr + " " + plain);
        if (!isNonBlank(location) && isNonBlank(region)) location = region;
        String exp = matchFirst(EXPERIENCE_PATTERN, plain);
        String deg = matchFirst(DEGREE_PATTERN, plain);
        List<String> welfares = extractKeywords(plain, WELFARE_KEYWORDS);
        String visa = null;
        for (String vk : VISA_KEYWORDS) {
            if (plain.contains(vk)) {
                visa = vk;
                break;
            }
        }

        return WpinDetailDraft.builder()
                .jobDescription(desc)
                .salary(salary)
                .location(location)
                .countryRegion(region != null ? region : location)
                .experience(exp)
                .degree(deg)
                .industry(industry)
                .companyScale(scale)
                .companyAddress(addr)
                .visaSupport(visa)
                .welfareTags(welfares)
                .build();
    }

    public CollectionResult executeCollection(
            Long explicitTrackId,
            BooleanSupplier stopRequested,
            Consumer<JobProgressMessage> progressSink
    ) {
        if (playwrightManager == null || wpinService == null) {
            return CollectionResult.builder()
                    .summaryMessage("外聘网采集服务或浏览器管理器未就绪")
                    .build();
        }
        WpinConfigDto cfg = wpinService.getConfig();
        List<WpinService.KeywordTask> keywordTasks = wpinService.resolveKeywordTasks(explicitTrackId);
        if (keywordTasks.isEmpty()) {
            return CollectionResult.builder().summaryMessage("当前求职方向无法参与外聘网采集").build();
        }
        List<String> targetRegions = cfg.getTargetRegions() != null ? cfg.getTargetRegions() : List.of();
        int detailBudgetLeft = Math.min(cfg.getDetailBudgetPerRun(), wpinService.remainingDailyDetailBudget());

        emitProgress(progressSink, "正在启动免登录受控浏览器访问外聘网...", 0, keywordTasks.size());

        return playwrightManager.callWithUnauthenticatedPage(page -> {
            int scanned = 0;
            int newlyInserted = 0;
            int detailFetched = 0;
            boolean riskPaused = false;
            String riskVerifyUrl = null;
            Map<String, WpinJobEntity> needDetails = new LinkedHashMap<>();
            Set<Long> scannedTrackIds = new LinkedHashSet<>();
            boolean scannedUnbound = false;

            for (int kwIdx = 0; kwIdx < keywordTasks.size(); kwIdx++) {
                if (stopRequested != null && stopRequested.getAsBoolean()) break;
                WpinService.KeywordTask kwTask = keywordTasks.get(kwIdx);
                int kwScanned = 0;
                for (int pageNo = 1; pageNo <= MAX_LIST_PAGES_PER_KEYWORD; pageNo++) {
                    if (stopRequested != null && stopRequested.getAsBoolean()) break;
                    if (kwScanned >= cfg.getMaxJobsPerKeyword()) break;

                    String listUrl = buildListUrl(kwTask.keyword(), pageNo);
                    emitProgress(progressSink,
                            String.format("正在浏览外聘网列表（%s · 第 %d 页）...",
                                    isNonBlank(kwTask.keyword()) ? kwTask.keyword() : "最新综合出海岗", pageNo),
                            kwIdx, keywordTasks.size());

                    page.navigate(listUrl, new Page.NavigateOptions()
                            .setTimeout(25_000)
                            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                    page.waitForTimeout(1600);

                    String html = safeContent(page);
                    String title = safeTitle(page);
                    String currentUrl = safeUrl(page);
                    if (isAliyunWafOrSliderPage(currentUrl, title, html)) {
                        riskPaused = true;
                        riskVerifyUrl = currentUrl;
                        if (platformRiskCooldown != null) {
                            platformRiskCooldown.recordPause(ScoringModels.PLATFORM_WPIN, Instant.now());
                        }
                        log.warn("外聘网列表页触发阿里云滑块安全验证，立即暂停等待人工通过: {}", currentUrl);
                        break;
                    }

                    List<WpinCardDraft> cards = parseListPageHtml(html);
                    if (cards.isEmpty()) break;

                    for (WpinCardDraft card : cards) {
                        if (kwScanned >= cfg.getMaxJobsPerKeyword()) break;
                        if (!matchesTargetRegions(card, targetRegions)) continue;

                        String jobKey = "wpin:" + card.getExternalJobId();
                        WpinJobEntity existing = wpinService.findByJobKey(jobKey);
                        WpinJobEntity entity = toEntityFromCard(card);
                        WpinService.UpsertOutcome outcome = wpinService.upsertJob(entity, false, kwTask.trackIds(), kwTask.keyword());
                        scanned++;
                        kwScanned++;
                        if (outcome.insertedNew()) newlyInserted++;
                        if (outcome.entity() != null) {
                            scannedTrackIds.addAll(kwTask.trackIds());
                            scannedUnbound |= kwTask.trackIds().isEmpty();
                        }

                        boolean alreadyHasJd = existing != null && isNonBlank(existing.getJobDescription())
                                && existing.getJobDescription().trim().length() >= 40;
                        if (!alreadyHasJd && outcome.entity() != null) {
                            needDetails.putIfAbsent(jobKey, outcome.entity());
                        }
                    }

                    if (cards.size() < 8) break;
                    page.waitForTimeout(900);
                }
                if (riskPaused) break;
            }

            // 阶段 2：按保守预算抓取缺少 JD 的详情页（遇阿里云 WAF 滑块立即暂停，绝不尝试绕过）
            int detailCap = Math.min(detailBudgetLeft, needDetails.size());
            if (!riskPaused && detailCap > 0) {
                int detailAttempts = 0;
                try {
                    for (WpinJobEntity target : needDetails.values()) {
                        if (detailAttempts >= detailCap || (stopRequested != null && stopRequested.getAsBoolean())) break;
                        if (target == null || !isNonBlank(target.getSourceUrl())) continue;

                        emitProgress(progressSink,
                                String.format("正在读取外聘网岗位详情 (%d/%d)：%s", detailAttempts + 1, detailCap, safe(target.getJobName())),
                                detailAttempts + 1, detailCap);

                        detailAttempts++;
                        try {
                            page.navigate(target.getSourceUrl(), new Page.NavigateOptions()
                                    .setTimeout(25_000)
                                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                            page.waitForTimeout(1800);
                        } catch (Exception navEx) {
                            log.debug("打开外聘网详情页超时或失败 ({}): {}", target.getSourceUrl(), navEx.getMessage());
                            continue;
                        }

                        String detailHtml = safeContent(page);
                        String detailTitle = safeTitle(page);
                        String detailUrl = safeUrl(page);
                        if (isAliyunWafOrSliderPage(detailUrl, detailTitle, detailHtml)) {
                            riskPaused = true;
                            riskVerifyUrl = detailUrl;
                            if (platformRiskCooldown != null) {
                                platformRiskCooldown.recordPause(ScoringModels.PLATFORM_WPIN, Instant.now());
                            }
                            log.warn("外聘网详情页触发阿里云 WAF 滑块验证，立即安全暂停并保留已采列表岗位: {}", detailUrl);
                            break;
                        }

                        WpinDetailDraft detail = parseDetailPageHtml(detailHtml, detailUrl);
                        WpinJobEntity patch = new WpinJobEntity();
                        patch.setExternalJobId(target.getExternalJobId());
                        patch.setJobKey(target.getJobKey());
                        patch.setJobName(target.getJobName());
                        patch.setCompanyName(target.getCompanyName());
                        patch.setSalary(detail.getSalary());
                        patch.setLocation(isNonBlank(detail.getLocation()) ? detail.getLocation() : target.getLocation());
                        patch.setCountryRegion(isNonBlank(detail.getCountryRegion()) ? detail.getCountryRegion() : target.getCountryRegion());
                        patch.setExperience(detail.getExperience());
                        patch.setDegree(detail.getDegree());
                        patch.setIndustry(detail.getIndustry());
                        patch.setCompanyScale(detail.getCompanyScale());
                        patch.setCompanyAddress(detail.getCompanyAddress());
                        patch.setJobDescription(detail.getJobDescription());
                        patch.setVisaSupport(detail.getVisaSupport());
                        patch.setWelfareTagsJson(WpinService.writeJson(detail.getWelfareTags()));
                        patch.setSourceUrl(target.getSourceUrl());

                        wpinService.upsertJob(patch, true, List.of(), null);
                        detailFetched++;
                        page.waitForTimeout(1200);
                    }
                } finally {
                    wpinService.recordDetailAttempts(detailAttempts);
                }
            }

            rescoreCollectedTracks(scannedTrackIds, scannedUnbound);

            String summary;
            if (riskPaused) {
                summary = String.format("本轮已保存 %d 个列表岗位（新增 %d / 补全详情 %d），遇到阿里云滑块安全验证已自动暂停，请在受控浏览器手动划过验证后点击「继续采集」。",
                        scanned, newlyInserted, detailFetched);
            } else {
                summary = String.format("外聘网采集完成：扫描 %d 岗（新增 %d 岗，补全详情 %d 岗）",
                        scanned, newlyInserted, detailFetched);
            }
            return CollectionResult.builder()
                    .scannedCount(scanned)
                    .newJobCount(newlyInserted)
                    .detailFetchedCount(detailFetched)
                    .riskPaused(riskPaused)
                    .riskVerifyUrl(riskVerifyUrl)
                    .summaryMessage(summary)
                    .build();
        });
    }

    private void rescoreCollectedTracks(Set<Long> trackIds, boolean scannedUnbound) {
        if (preScreenScoringService == null) return;
        if (jobTrackService != null) {
            for (Long trackId : trackIds) {
                try {
                    preScreenScoringService.rescoreAllJobs(ScoringModels.PLATFORM_WPIN,
                            jobTrackService.getProfileForTrack(trackId), trackId);
                } catch (Exception e) {
                    log.debug("外聘网方向 {} 初筛重算失败: {}", trackId, e.getMessage());
                }
            }
        }
        if (scannedUnbound && preferenceProfileService != null) {
            try {
                preScreenScoringService.rescoreAllJobs(ScoringModels.PLATFORM_WPIN,
                        preferenceProfileService.getOrCreateActiveProfile());
            } catch (Exception e) {
                log.debug("外聘网默认方向初筛重算失败: {}", e.getMessage());
            }
        }
    }

    private static String findSalary(String text) {
        Matcher matcher = SALARY_TEXT_PATTERN.matcher(text);
        while (matcher.find()) {
            String candidate = matcher.group().trim();
            if (isRecognizedSalary(candidate)) return candidate;
        }
        return null;
    }

    private static boolean isRecognizedSalary(String salary) {
        if (!isNonBlank(salary)) return false;
        if (salary.contains("面议")) return true;
        BossService.StructuredSalary parsed = BossService.parseSalaryWithCurrency(salary);
        return parsed != null && parsed.minAmount() != null;
    }

    public static String buildListUrl(String keyword, int pageNo) {
        StringBuilder sb = new StringBuilder(LIST_URL_TEMPLATE);
        List<String> params = new ArrayList<>();
        if (isNonBlank(keyword)) {
            params.add("key=" + URLEncoder.encode(keyword.trim(), StandardCharsets.UTF_8));
        }
        if (pageNo > 1) {
            params.add("page=" + pageNo);
        }
        if (!params.isEmpty()) {
            sb.append('?').append(String.join("&", params));
        }
        return sb.toString();
    }

    private static boolean matchesTargetRegions(WpinCardDraft card, List<String> targetRegions) {
        if (targetRegions == null || targetRegions.isEmpty()) return true;
        String combined = (safe(card.getLocation()) + " " + safe(card.getCountryRegion()) + " " + safe(card.getJobName()))
                .toLowerCase(Locale.ROOT);
        String continent = OverseasLocationCatalog.extractContinent(card.getLocation(), card.getCountryRegion());
        for (String target : targetRegions) {
            if (!isNonBlank(target)) continue;
            String t = target.trim().toLowerCase(Locale.ROOT);
            if (combined.contains(t)) return true;
            if (continent != null && continent.toLowerCase(Locale.ROOT).contains(t)) return true;
        }
        return false;
    }

    private static WpinJobEntity toEntityFromCard(WpinCardDraft card) {
        WpinJobEntity e = new WpinJobEntity();
        e.setExternalJobId(card.getExternalJobId());
        e.setJobKey("wpin:" + card.getExternalJobId());
        e.setJobName(card.getJobName());
        e.setCompanyName(card.getCompanyName());
        e.setSalary(card.getSalary());
        e.setLocation(card.getLocation());
        e.setCountryRegion(card.getCountryRegion());
        e.setExperience(card.getExperience());
        e.setDegree(card.getDegree());
        e.setPublishedAt(card.getPublishedAt());
        e.setSourceUrl(card.getSourceUrl());
        e.setWelfareTagsJson(WpinService.writeJson(card.getWelfareTags()));
        return e;
    }

    private static void emitProgress(Consumer<JobProgressMessage> sink, String message, int current, int total) {
        if (sink == null) return;
        try {
            JobProgressMessage msg = new JobProgressMessage();
            msg.setType("PROGRESS");
            msg.setMessage(message);
            msg.setCurrent(current);
            msg.setTotal(total);
            sink.accept(msg);
        } catch (Exception ignored) {}
    }

    private static List<String> extractKeywords(String text, List<String> dict) {
        if (!isNonBlank(text)) return List.of();
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (String kw : dict) {
            if (text.contains(kw)) found.add(kw);
        }
        return new ArrayList<>(found);
    }

    private static String firstMatchGroup(String text, String... patterns) {
        if (!isNonBlank(text)) return null;
        for (String p : patterns) {
            Matcher m = Pattern.compile(p).matcher(text);
            if (m.find() && m.groupCount() >= 1) {
                String g = m.group(1);
                if (isNonBlank(g)) return g;
            }
        }
        return null;
    }

    private static String matchFirst(Pattern pattern, String text) {
        if (!isNonBlank(text)) return null;
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group().trim() : null;
    }

    private static String cleanText(String htmlFragment) {
        if (!isNonBlank(htmlFragment)) return "";
        String noScript = htmlFragment
                .replaceAll("(?is)<script[^>]*>.*?</script>", " ")
                .replaceAll("(?is)<style[^>]*>.*?</style>", " ")
                .replaceAll("(?s)<[^>]+>", " ");
        return unescapeEntities(noScript).replaceAll("\\s+", " ").trim();
    }

    private static String cleanMultilineText(String htmlFragment) {
        if (!isNonBlank(htmlFragment)) return "";
        String withNewlines = htmlFragment
                .replaceAll("(?is)<script[^>]*>.*?</script>", "")
                .replaceAll("(?is)<style[^>]*>.*?</style>", "")
                .replaceAll("(?i)<(?:br|/p|/div|/li)\\s*/?>", "\n")
                .replaceAll("(?s)<[^>]+>", " ");
        return unescapeEntities(withNewlines)
                .replaceAll("[ \\t\\r]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private static String unescapeEntities(String s) {
        return s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
    }

    private static String safeContent(Page page) {
        try { return page.content(); } catch (Exception e) { return ""; }
    }

    private static String safeTitle(Page page) {
        try { return page.title(); } catch (Exception e) { return ""; }
    }

    private static String safeUrl(Page page) {
        try { return page.url(); } catch (Exception e) { return ""; }
    }

    private static String safe(String s) {
        return s != null ? s.trim() : "";
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.isBlank();
    }
}
