package com.zeqi.worker.zhilian;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zeqi.application.entity.ZhilianJobDataEntity;
import com.zeqi.application.service.ZhilianService;
import com.zeqi.worker.utils.JobUtils;
import com.zeqi.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.ElementHandle;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.WaitUntilState;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 智联招聘采集与投递执行器（Phase 5-B1 加固版）。
 * <p>
 * 默认采用安全纯采集模式（autoDeliver = false，不自动点击投递按钮）：
 * - 拦截搜索 JSON API + DOM 卡片双路提取，标签以 JSON 数组存储供 10 维评分直接消费；
 * - 接入观测生命周期与复扫异动记录；
 * - 支持增量快扫（MONITOR_SCAN）与全量采集（FULL_DELIVERY），对新岗及冷却期外缺 JD 老岗按预算轻量回补；
 * - 支持严格停止检查、安全验证前置检测与三态回执核验的单岗申请（deliverSingleJob）。
 */
@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class ZhiLian {

    public enum ExecutionMode {
        FULL_DELIVERY,
        MONITOR_SCAN
    }

    public record RunSummary(
            int scannedCount,
            int newJobCount,
            int qualifiedNewJobCount,
            int deliveredCount,
            int listRefreshedCount,
            int detailClickedCount,
            int changeDetectedCount,
            boolean hitSecurityVerify,
            boolean hitDailyLimit,
            boolean stoppedByUser,
            List<Long> newJobIds,
            Map<Long, List<Long>> newJobIdsByTrack
    ) {
        public RunSummary(
                int scannedCount,
                int newJobCount,
                int qualifiedNewJobCount,
                int deliveredCount,
                int listRefreshedCount,
                int detailClickedCount,
                int changeDetectedCount,
                boolean hitSecurityVerify,
                boolean hitDailyLimit,
                boolean stoppedByUser,
                List<Long> newJobIds
        ) {
            this(scannedCount, newJobCount, qualifiedNewJobCount, deliveredCount, listRefreshedCount, detailClickedCount, changeDetectedCount, hitSecurityVerify, hitDailyLimit, stoppedByUser, newJobIds, Map.of());
        }
}

    public enum ApplyState {
        CONFIRMED_SUCCESS,
        EXPLICIT_FAILURE,
        UNCONFIRMED
    }

    public record ApplyOutcome(
            ApplyState state,
            String message
    ) {}

    public record SingleDeliverResult(
            boolean success,
            String deliveryStatus,
            String message
    ) {}

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String HOME_URL = "https://www.zhaopin.com/sou/";

    @Setter
    private Page page;

    @Setter
    private ZhilianConfig config;

    @Setter
    private ProgressCallback progressCallback;

    @Setter
    private Supplier<Boolean> shouldStopCallback;

    @Setter
    private Long activeTrackId;

    @Setter
    private String activeTrackName;

    private final ZhilianService zhilianService;

    private boolean isLimit = false;
    private boolean hitSecurityVerify = false;
    private boolean stoppedByUser = false;
    private int scannedCount = 0;
    private int newJobCount = 0;
    private int deliveredCount = 0;
    private int listRefreshedCount = 0;
    private int detailClickedCount = 0;
    private int changeDetectedCount = 0;
    private boolean initialBaselineRun = false;
    private final List<Long> newJobIds = new ArrayList<>();
    private final Map<String, ZhilianJobDataEntity> interceptedJobsById = new ConcurrentHashMap<>();

    private record PageJob(
            int index,
            Long rowId,
            String jobId,
            String jobTitle,
            String companyName,
            String deliveryStatus,
            boolean skipAutoDeliver
    ) {}

    @FunctionalInterface
    public interface ProgressCallback {
        void accept(String message, Integer current, Integer total);
    }

    public void prepare() {
        log.info("智联招聘准备工作开始...");
        isLimit = false;
        hitSecurityVerify = false;
        stoppedByUser = false;
        scannedCount = 0;
        newJobCount = 0;
        deliveredCount = 0;
        listRefreshedCount = 0;
        detailClickedCount = 0;
        changeDetectedCount = 0;
        newJobIds.clear();
        interceptedJobsById.clear();
        try {
            initialBaselineRun = zhilianService.countAllJobs() == 0;
            log.info("智联今日已投={}，投递尝试={}，详情尝试={}", zhilianService.countTodayDeliveredJobs(),
                    zhilianService.countTodayDeliverAttempts(), zhilianService.countTodayDetailFetches());
        } catch (Exception e) {
            log.debug("初始化智联当日统计失败: {}", e.getMessage());
        }
        log.info("智联招聘准备工作完成（autoDeliver={}）", isConfigAutoDeliverEnabled());
    }

    /** 兼容旧调用，返回投递数量 */
    public int execute() {
        return execute(ExecutionMode.FULL_DELIVERY, null).deliveredCount();
    }

    public RunSummary execute(ExecutionMode mode) {
        return execute(mode, null);
    }

    /**
     * 按指定模式执行智联采集/投递任务并返回完整运行汇总。
     *
     * @param requestedAutoDeliver 可选显式模式覆盖；当为 false 时即使库里开启了自动投递，也严格执行纯采集（双保险）
     */
    public RunSummary execute(ExecutionMode mode, Boolean requestedAutoDeliver) {
        ExecutionMode effectiveMode = mode != null ? mode : ExecutionMode.FULL_DELIVERY;
        boolean effectiveAutoDeliver = resolveEffectiveAutoDeliver(config, requestedAutoDeliver);
        String modeLabel = effectiveMode == ExecutionMode.MONITOR_SCAN
                ? "增量快扫"
                : (effectiveAutoDeliver ? "全量采集并投递" : "全量纯采集");

        log.info("智联招聘 {} 任务开始（configAutoDeliver={}, requested={}, effective={}）...",
                modeLabel, isConfigAutoDeliverEnabled(), requestedAutoDeliver, effectiveAutoDeliver);
        long startTime = System.currentTimeMillis();

        List<String> keywords = (config != null && config.getKeywords() != null)
                ? config.getKeywords().stream().filter(k -> k != null && !k.isBlank()).toList()
                : Collections.emptyList();

        if (keywords.isEmpty()) {
            sendProgress("未配置搜索关键词，请先在智联「平台配置」填写或套用全局偏好", null, null);
            return buildSummary();
        }

        Consumer<Response> responseListener = this::handleSearchApiResponse;
        if (page != null) {
            page.onResponse(responseListener);
        }

        try {
            int kwIdx = 0;
            for (String keyword : keywords) {
                kwIdx++;
                if (shouldStop()) {
                    stoppedByUser = true;
                    sendProgress("任务已手动停止", null, null);
                    break;
                }
                if (hitSecurityVerify) {
                    sendProgress("检测到智联安全验证或登录态失效，已暂停任务保护账号", null, null);
                    break;
                }
                if (effectiveAutoDeliver && isLimit) {
                    sendProgress("今日自动投递已达上限，剩余关键词转为安全停止", null, null);
                    break;
                }

                sendProgress(String.format("正在%s关键词 [%d/%d]：%s", modeLabel, kwIdx, keywords.size(), keyword),
                        kwIdx, keywords.size());
                String baseUrl = buildBaseUrl(1);
                collectByKeyword(keyword, baseUrl, effectiveMode, effectiveAutoDeliver);
            }

            long duration = System.currentTimeMillis() - startTime;
            String message = String.format(
                    "智联招聘%s完成：扫描 %d 岗，新入库 %d 岗，刷新老岗 %d 岗，投递 %d 岗，用时 %s",
                    modeLabel, scannedCount, newJobCount, listRefreshedCount, deliveredCount, formatDuration(duration)
            );
            log.info(message);
            sendProgress(message, null, null);
        } catch (Exception e) {
            log.error("智联招聘任务执行异常", e);
            sendProgress(com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "智联招聘任务执行失败"), null, null);
        } finally {
            if (page != null) {
                try {
                    page.offResponse(responseListener);
                } catch (Exception ignored) {}
            }
        }

        return buildSummary();
    }

    /** 双保险：只有已保存配置允许且调用方未显式要求纯采集时，才允许自动投递 */
    public static boolean resolveEffectiveAutoDeliver(ZhilianConfig cfg, Boolean requestedAutoDeliver) {
        boolean saved = cfg != null && Boolean.TRUE.equals(cfg.getAutoDeliver());
        if (Boolean.FALSE.equals(requestedAutoDeliver)) {
            return false;
        }
        return saved;
    }

    /**
     * 对指定已入库智联岗位执行单条申请（带停止检查 + 温和三态回执核验，不盲判成功）。
     */
    public SingleDeliverResult deliverSingleJob(ZhilianJobDataEntity entity) {
        if (entity == null) {
            return new SingleDeliverResult(false, "未投递", "岗位记录不存在");
        }
        if (shouldStop()) {
            return new SingleDeliverResult(false, safeDeliveryStatus(entity), "已收到停止请求，已取消本次投递");
        }
        String url = entity.getJobLink();
        if (url == null || url.isBlank()) {
            return new SingleDeliverResult(false, safeDeliveryStatus(entity), "该岗位缺少智联详情链接，请先刷新采集或前往官网投递");
        }
        if ("已投递".equals(entity.getDeliveryStatus())) {
            return new SingleDeliverResult(true, "已投递", "该岗位已标记为已投递");
        }

        try {
            page.bringToFront();
            page.navigate(url, new Page.NavigateOptions()
                    .setTimeout(30_000)
                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
            PlaywrightUtil.sleep(2);

            if (shouldStop()) {
                return new SingleDeliverResult(false, safeDeliveryStatus(entity), "已收到停止请求，已在点击前取消投递");
            }
            if (isSecurityOrLoginPage(page)) {
                return new SingleDeliverResult(false, "未投递", "检测到智联登录跳转或安全验证，请在浏览器完成登录后重试");
            }

            // 顺手补抓一次详情 JD
            try {
                enrichDetailFromCurrentPage(page, entity.getId());
            } catch (Exception ignored) {}

            if (shouldStop()) {
                return new SingleDeliverResult(false, safeDeliveryStatus(entity), "已收到停止请求，已在点击前取消投递");
            }

            // 1. 点击前仅检查目标申请按钮自身状态（绝不扫整页无关「收藏成功」等 toast），且仅同步已有状态不写入今天 delivered_at
            if (isAlreadyAppliedButtonVisible(page)) {
                zhilianService.syncAlreadyDeliveredById(entity.getId());
                return new SingleDeliverResult(true, "已投递", "智联页面申请按钮显示「已申请/已投递」，已同步为已投递");
            }

            // 2. 查找申请按钮
            Locator applyBtn = findDetailApplyButton(page);
            if (applyBtn == null) {
                return new SingleDeliverResult(false, "未投递", "未在智联详情页找到可点击的「申请职位」按钮（岗位可能已下线或页面结构变化），建议点原页手动投递");
            }

            if (shouldStop()) {
                return new SingleDeliverResult(false, safeDeliveryStatus(entity), "已收到停止请求，已在点击前取消投递");
            }

            // 点击前绑定稳定 DOM 句柄，防止按钮文案从「申请职位」变为「已申请」后原文本定位器失效
            ElementHandle clickedHandle = safeElementHandle(applyBtn);

            AtomicBoolean popupSawSuccess = new AtomicBoolean(false);
            AtomicReference<String> popupFailureReason = new AtomicReference<>(null);
            Consumer<Page> popupHandler = createApplyPopupHandler(popupSawSuccess, popupFailureReason);
            page.context().onPage(popupHandler);
            try {
                applyBtn.scrollIntoViewIfNeeded();
                // 滚动定位后、点击前再次检查停止标志，彻底堵住滚动期间停止仍触发点击的竞态窗口
                if (shouldStop()) {
                    return new SingleDeliverResult(false, safeDeliveryStatus(entity), "已收到停止请求，已在滚动后取消点击申请");
                }
                zhilianService.recordDeliverAttempt();
                if (shouldStop()) {
                    return new SingleDeliverResult(false, safeDeliveryStatus(entity), "已收到停止请求，已在点击前取消投递");
                }
                applyBtn.click(new Locator.ClickOptions().setTimeout(10_000));
                PlaywrightUtil.sleep(2);
            } finally {
                try { page.context().offPage(popupHandler); } catch (Exception ignored) {}
            }

            // 3. 单岗与批量共用精确三态回执核验
            ApplyOutcome outcome = evaluateApplyOutcome(page, applyBtn, clickedHandle, popupSawSuccess.get(), popupFailureReason.get());
            if (outcome.state() == ApplyState.CONFIRMED_SUCCESS) {
                zhilianService.markDeliveredById(entity.getId());
                return new SingleDeliverResult(true, "已投递",
                        "已向智联岗位【" + safeStr(entity.getCompanyName()) + " - " + safeStr(entity.getJobTitle()) + "】提交申请");
            }
            if (outcome.state() == ApplyState.EXPLICIT_FAILURE) {
                return new SingleDeliverResult(false, "投递失败", outcome.message());
            }
            return new SingleDeliverResult(false, "待核对", outcome.message());
        } catch (Exception e) {
            log.error("智联单岗投递失败 (id={}): {}", entity.getId(), e.getMessage());
            return new SingleDeliverResult(false, "投递失败",
                    com.zeqi.application.util.UserFriendlyErrorTranslator.translate(e, "智联单岗申请失败"));
        }
    }

    private Consumer<Page> createApplyPopupHandler(AtomicBoolean popupSawSuccess, AtomicReference<String> popupFailureReason) {
        return (Page newPage) -> {
            try {
                if (newPage.opener() == page) {
                    PlaywrightUtil.sleep(1);
                    try {
                        String popUrl = safeUrl(newPage).toLowerCase(Locale.ROOT);
                        String popText = "";
                        try {
                            String bodyTxt = newPage.locator("body").textContent();
                            if (bodyTxt != null) popText = bodyTxt;
                        } catch (Exception ignored) {}
                        if (popUrl.contains("passport.zhaopin.com") || popUrl.contains("login")) {
                            popupFailureReason.set("弹出页要求重新登录智联");
                        } else if (popText.contains("达到上限")) {
                            isLimit = true;
                            popupFailureReason.set("智联今日投递次数已达上限");
                        } else if (popText.contains("完善简历") || popText.contains("简历不完整") || popText.contains("无法申请")) {
                            popupFailureReason.set("智联弹出页提示简历不完整或无法申请");
                        } else if (popText.contains("申请成功") || popText.contains("投递成功")) {
                            popupSawSuccess.set(true);
                        }
                    } catch (Exception ignored) {}
                    try { newPage.close(); } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
        };
    }

    /**
     * 单岗与批量共用的精确三态回执判定：
     * 1. 先检查弹出页失败、登录/风控跳转、每日上限；
     * 2. 再检查本次申请按钮自身变为「已申请/已投递」或明确的投递成功回执弹窗（不扫无关「收藏成功」）；
     * 3. 再仅在弹窗/toast/错误容器中检查失败提示（绝不扫整页普通 div 避开侧栏常驻「完善简历」引导）；
     * 4. 其余归为 UNCONFIRMED，绝不盲判已投。
     */
    ApplyOutcome evaluateApplyOutcome(
            Page targetPage,
            Locator clickedBtn,
            boolean popupSawSuccess,
            String popupFailureReason
    ) {
        return evaluateApplyOutcome(targetPage, clickedBtn, null, popupSawSuccess, popupFailureReason);
    }

    ApplyOutcome evaluateApplyOutcome(
            Page targetPage,
            Locator clickedBtn,
            ElementHandle clickedHandle,
            boolean popupSawSuccess,
            String popupFailureReason
    ) {
        if (popupFailureReason != null && !popupFailureReason.isBlank()) {
            return new ApplyOutcome(ApplyState.EXPLICIT_FAILURE, popupFailureReason);
        }
        if (isSecurityOrLoginPage(targetPage)) {
            hitSecurityVerify = true;
            return new ApplyOutcome(ApplyState.EXPLICIT_FAILURE, "点击申请后触发智联登录或安全验证，未完成投递");
        }
        if (checkIsLimit()) {
            return new ApplyOutcome(ApplyState.EXPLICIT_FAILURE, "智联今日投递次数已达上限");
        }

        // 先判目标按钮自身状态变化（支持稳定 DOM 句柄跨文案变化捕获）+ 明确的投递成功回执
        if (popupSawSuccess || hasScopedApplySuccessReceipt(targetPage, clickedBtn, clickedHandle)) {
            return new ApplyOutcome(ApplyState.CONFIRMED_SUCCESS, "已确认智联申请成功");
        }

        // 仅检查弹窗/toast/错误容器内的失败原因
        String explicitFailure = detectScopedApplyFailure(targetPage);
        if (explicitFailure != null) {
            return new ApplyOutcome(ApplyState.EXPLICIT_FAILURE, explicitFailure);
        }

        return new ApplyOutcome(
                ApplyState.UNCONFIRMED,
                "已点击智联申请按钮但未检测到「已申请 / 申请成功」回执，为防误判暂未标记已投；请前往智联原页确认（避免重复点击）"
        );
    }

    private boolean isAlreadyAppliedButtonVisible(Page targetPage) {
        try {
            Locator appliedBtn = targetPage.locator(
                    "button.summary-plane__action:has-text('已申请'), button.summary-plane__action:has-text('已投递'), " +
                    "a.a-job-apply-button:has-text('已申请'), a.a-job-apply-button:has-text('已投递'), " +
                    "button.collect-and-apply__btn:has-text('已申请'), button.collect-and-apply__btn:has-text('已投递'), " +
                    ".summary-plane__action--applied, " +
                    "button:has-text('已申请'), button:has-text('已投递')"
            ).first();
            return appliedBtn.count() > 0 && isVisibleSafe(appliedBtn);
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean hasScopedApplySuccessReceipt(Page targetPage, Locator clickedBtn, ElementHandle clickedHandle) {
        try {
            // 1. 最可靠信号：通过稳定 DOM 句柄读取本次被点击按钮（即使文案从「申请职位」变为「已申请」句柄仍有效）
            if (clickedHandle != null) {
                try {
                    String txt = clickedHandle.textContent();
                    if (txt != null && (txt.contains("已申请") || txt.contains("已投递"))) {
                        return true;
                    }
                    String cls = clickedHandle.getAttribute("class");
                    if (cls != null && (cls.contains("--applied") || cls.contains("is-applied") || cls.contains("delivered"))) {
                        return true;
                    }
                } catch (Exception ignored) {}
            }
            // 2. 兼容原 Locator 检查
            if (clickedBtn != null && clickedBtn.count() > 0) {
                String txt = clickedBtn.textContent();
                if (txt != null && (txt.contains("已申请") || txt.contains("已投递"))) {
                    return true;
                }
                String cls = clickedBtn.getAttribute("class");
                if (cls != null && (cls.contains("--applied") || cls.contains("is-applied") || cls.contains("delivered"))) {
                    return true;
                }
            }
            // 3. 详情页申请按钮状态类或明确「申请成功 / 投递成功」回执弹窗（绝不匹配泛「成功」避免「收藏成功」误判）
            Locator receipt = targetPage.locator(
                    ".summary-plane__action--applied, " +
                    "button.summary-plane__action:has-text('已申请'), button.summary-plane__action:has-text('已投递'), " +
                    "a.a-job-apply-button:has-text('已申请'), a.a-job-apply-button:has-text('已投递'), " +
                    "div.deliver-dialog:has-text('申请成功'), div.deliver-dialog:has-text('投递成功'), " +
                    "[role='dialog']:has-text('申请成功'), [role='dialog']:has-text('投递成功'), " +
                    "[class*='dialog']:has-text('申请成功'), [class*='dialog']:has-text('投递成功'), " +
                    "[class*='toast']:has-text('申请成功'), [class*='toast']:has-text('投递成功'), " +
                    "[class*='message']:has-text('申请成功'), [class*='message']:has-text('投递成功')"
            ).first();
            return receipt.count() > 0 && isVisibleSafe(receipt);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static ElementHandle safeElementHandle(Locator loc) {
        if (loc == null) return null;
        try {
            return loc.elementHandle(new Locator.ElementHandleOptions().setTimeout(1500));
        } catch (Exception ignored) {
            return null;
        }
    }

    private String detectScopedApplyFailure(Page targetPage) {
        try {
            // 严格限定在弹窗 / toast / message / 申请工作流容器中检测失败提示，绝不扫描整页普通 div（避开侧栏常驻「完善简历」提示）
            String containerSel = "[role='dialog'], [role='alert'], [class*='modal'], [class*='dialog'], " +
                    "[class*='toast'], [class*='message'], [class*='notice'], div.a-job-apply-workflow";
            Locator containers = targetPage.locator(containerSel);
            int n = Math.min(containers.count(), 20);
            for (int i = 0; i < n; i++) {
                Locator el = containers.nth(i);
                if (!isVisibleSafe(el)) continue;
                String txt = el.textContent();
                if (txt == null || txt.isBlank()) continue;
                String compact = txt.trim().replaceAll("\\s+", " ");
                if (compact.contains("达到上限")) {
                    isLimit = true;
                    return "智联今日投递次数已达上限";
                }
                if (compact.contains("简历不完整") || compact.contains("完善简历") || compact.contains("无法申请")
                        || compact.contains("该职位已下线") || compact.contains("停止招聘")
                        || compact.contains("暂无法申请") || compact.contains("投递失败") || compact.contains("申请失败")) {
                    return "智联提示未能完成申请：" + (compact.length() > 60 ? compact.substring(0, 60) : compact);
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void collectByKeyword(String keyword, String baseUrl, ExecutionMode mode, boolean effectiveAutoDeliver) {
        int maxScanForKeyword = mode == ExecutionMode.MONITOR_SCAN
                ? Math.max(0, config.getMonitorMaxScan() != null ? config.getMonitorMaxScan() : ZhilianConfig.DEFAULT_MONITOR_MAX_SCAN)
                : Integer.MAX_VALUE;
        int maxPages = mode == ExecutionMode.MONITOR_SCAN ? 5 : 30;
        int scannedForKeyword = 0;

        try {
            log.info("开始采集智联关键词: {} (mode={}, maxScan={}, autoDeliver={})", keyword, mode, maxScanForKeyword, effectiveAutoDeliver);
            page.navigate(baseUrl, new Page.NavigateOptions()
                    .setTimeout(30_000)
                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
            PlaywrightUtil.sleep(2);

            if (isSecurityOrLoginPage(page)) {
                hitSecurityVerify = true;
                log.warn("智联导航搜索页命中登录跳转或安全验证: {}", safeUrl(page));
                return;
            }

            Locator keywordInput = findKeywordInput();
            if (keywordInput == null || keywordInput.count() == 0) {
                log.warn("未找到智联搜索输入框，跳过关键词: {}", keyword);
                sendProgress("未找到智联搜索框，跳过关键词：" + keyword, null, null);
                return;
            }
            keywordInput.fill("");
            keywordInput.fill(keyword);
            try {
                keywordInput.press("Enter");
            } catch (Exception ignored) {}
            PlaywrightUtil.sleep(2);

            if (isSecurityOrLoginPage(page)) {
                hitSecurityVerify = true;
                log.warn("智联关键词搜索命中安全验证: {}", safeUrl(page));
                return;
            }

            try {
                page.waitForSelector("div.joblist-box__item",
                        new Page.WaitForSelectorOptions().setTimeout(12_000));
            } catch (Exception e) {
                if (isSecurityOrLoginPage(page)) {
                    hitSecurityVerify = true;
                    return;
                }
                log.warn("等待智联岗位列表超时，跳过关键词: {}", keyword);
                sendProgress("关键词「" + keyword + "」无岗位列表或加载超时", null, null);
                return;
            }

            int pageNum = 1;
            while (pageNum <= maxPages && scannedForKeyword < maxScanForKeyword) {
                if (shouldStop()) {
                    stoppedByUser = true;
                    return;
                }
                if (hitSecurityVerify) {
                    return;
                }

                sendProgress(String.format("正在采集「%s」第 %d 页（已扫 %d 岗）", keyword, pageNum, scannedCount),
                        pageNum, maxPages);

                int remainingBudget = maxScanForKeyword == Integer.MAX_VALUE
                        ? Integer.MAX_VALUE
                        : Math.max(0, maxScanForKeyword - scannedForKeyword);
                int processed = collectCurrentPage(keyword, remainingBudget, effectiveAutoDeliver);
                if (processed < 0 || hitSecurityVerify || stoppedByUser) {
                    break;
                }
                scannedForKeyword += processed;
                if (scannedForKeyword >= maxScanForKeyword) {
                    log.info("关键词【{}】已达本轮上限 {} 岗，结束翻页", keyword, maxScanForKeyword);
                    break;
                }

                PlaywrightUtil.sleep(2);
                if (isSecurityOrLoginPage(page)) {
                    hitSecurityVerify = true;
                    break;
                }
                if (isNextDisabled()) {
                    log.info("关键词【{}】已到末页，结束翻页", keyword);
                    break;
                }

                Locator nextBtn = page.locator("a.soupager__btn:has-text(\"下一页\")");
                if (nextBtn.count() > 0) {
                    try { nextBtn.first().scrollIntoViewIfNeeded(); } catch (Exception ignored) {}
                    nextBtn.first().click();
                    PlaywrightUtil.sleep(2);
                    // 翻页后先检测是否被弹到登录/风控验证页，避免白等卡片超时漏记风控状态
                    if (isSecurityOrLoginPage(page)) {
                        hitSecurityVerify = true;
                        log.warn("智联翻页后命中安全验证/登录重定向: {}", safeUrl(page));
                        break;
                    }
                    pageNum++;
                } else {
                    break;
                }
            }
        } catch (Exception e) {
            log.error("采集智联关键词【{}】出现异常", keyword, e);
        }
    }

    /**
     * 采集当前页岗位；仅在双保险确认开启自动投递且未触发风控时，才在每日限额内触发投递。
     */
    private int collectCurrentPage(String keyword, int remainingBudget, boolean effectiveAutoDeliver) {
        try {
            // 先检测风控/登录页，再等待卡片渲染
            if (isSecurityOrLoginPage(page)) {
                hitSecurityVerify = true;
                return -1;
            }
            try {
                page.waitForSelector("div.joblist-box__item",
                        new Page.WaitForSelectorOptions().setTimeout(12_000));
            } catch (Exception waitEx) {
                if (isSecurityOrLoginPage(page)) {
                    hitSecurityVerify = true;
                }
                throw waitEx;
            }

            if (isSecurityOrLoginPage(page)) {
                hitSecurityVerify = true;
                return -1;
            }

            Locator cards = page.locator("div.joblist-box__item");
            int count = cards.count();
            int limitCount = Math.min(count, remainingBudget);
            log.info("智联当前页检测到 {} 岗，本轮处理 {} 岗", count, limitCount);

            int cooldownHours = config.getMonitorDetailCooldownHours() != null
                    ? config.getMonitorDetailCooldownHours() : ZhilianConfig.DEFAULT_MONITOR_DETAIL_COOLDOWN_HOURS;
            LocalDateTime cooldownCutoff = LocalDateTime.now().minusHours(Math.max(1, cooldownHours));

            List<PageJob> pageJobs = new ArrayList<>();
            List<ZhilianJobDataEntity> detailCandidates = new ArrayList<>();

            for (int i = 0; i < limitCount; i++) {
                if (shouldStop()) {
                    stoppedByUser = true;
                    return -1;
                }

                Locator card = cards.nth(i);
                ZhilianJobDataEntity entity = extractCardEntity(card);
                if (entity == null) continue;

                if (entity.getJobId() != null) {
                    ZhilianJobDataEntity apiInfo = interceptedJobsById.get(entity.getJobId());
                    if (apiInfo != null) {
                        mergeEnrichedFields(entity, apiInfo);
                    }
                }

                if (activeTrackId != null && activeTrackId > 0) {
                    entity.setTrackIdsJson(com.zeqi.application.scoring.service.JobTrackService.mergeTrackIdsJson(
                            entity.getTrackIdsJson(), activeTrackId));
                }
                ZhilianService.UpsertObservationResult res =
                        zhilianService.upsertObservedJob(entity, keyword, initialBaselineRun);
                if (res == null || res.entity() == null) continue;

                scannedCount++;
                ZhilianJobDataEntity saved = res.entity();
                boolean ignoredOrClosed = Integer.valueOf(1).equals(saved.getUserIgnored())
                        || Integer.valueOf(1).equals(saved.getUserArchived())
                        || "CLOSED_CONFIRMED".equalsIgnoreCase(saved.getObservationStatus());

                if (res.isNew()) {
                    newJobCount++;
                    if (saved.getId() != null) {
                        newJobIds.add(saved.getId());
                    }
                } else {
                    listRefreshedCount++;
                    if (res.salaryChanged()) {
                        changeDetectedCount++;
                    }
                }

                // 新岗以及冷却期外仍缺 JD 的活跃老岗，在预算内统一轻量回补详情
                boolean missingJd = isBlank(saved.getJobDescription()) && !isBlank(saved.getJobLink());
                boolean eligibleForDetail = missingJd && !ignoredOrClosed
                        && (res.isNew() || saved.getLastDetailFetchedAt() == null || saved.getLastDetailFetchedAt().isBefore(cooldownCutoff));
                if (eligibleForDetail) {
                    detailCandidates.add(saved);
                }

                pageJobs.add(new PageJob(
                        i,
                        saved.getId(),
                        saved.getJobId(),
                        saved.getJobTitle(),
                        saved.getCompanyName(),
                        saved.getDeliveryStatus(),
                        ignoredOrClosed
                ));
            }

            // 低风控受控详情补抓（在独立临时标签页执行）
            fetchDetailsWithinBudget(detailCandidates);

            // 若详情补抓期间触发安全验证或手动停止，绝不进入当页自动投递
            if (hitSecurityVerify || stoppedByUser) {
                return -1;
            }

            // 仅当双保险确认开启「自动投递」时，才执行列表投递（跳过已投 / 已忽略 / 已归档 / 已停招）
            if (effectiveAutoDeliver) {
                int dailyCap = config.getDailyDeliverLimit() != null
                        ? config.getDailyDeliverLimit()
                        : ZhilianConfig.DEFAULT_DAILY_DELIVER_LIMIT;

                for (PageJob pj : pageJobs) {
                    if (shouldStop()) {
                        stoppedByUser = true;
                        return -1;
                    }
                    if (hitSecurityVerify || isSecurityOrLoginPage(page)) {
                        hitSecurityVerify = true;
                        return -1;
                    }
                    if ("已投递".equals(pj.deliveryStatus()) || pj.skipAutoDeliver()) {
                        continue;
                    }

                    Locator card = page.locator("div.joblist-box__item").nth(pj.index());
                    Locator applyBtn = card.locator("button.collect-and-apply__btn").first();
                    if (applyBtn.count() == 0) {
                        continue;
                    }
                    try {
                        ElementHandle clickedHandle = safeElementHandle(applyBtn);
                        AtomicBoolean popupSawSuccess = new AtomicBoolean(false);
                        AtomicReference<String> popupFailureReason = new AtomicReference<>(null);
                        Consumer<Page> closer = createApplyPopupHandler(popupSawSuccess, popupFailureReason);
                        page.context().onPage(closer);
                        try {
                            applyBtn.scrollIntoViewIfNeeded();
                            if (shouldStop()) {
                                stoppedByUser = true;
                                return -1;
                            }
                            if (!zhilianService.reserveDeliverAttempt(dailyCap)) {
                                isLimit = true;
                                log.info("智联自动投递尝试已达今日自定义上限 {}", dailyCap);
                                return -1;
                            }
                            if (shouldStop()) {
                                stoppedByUser = true;
                                return -1;
                            }
                            applyBtn.click();
                            PlaywrightUtil.sleep(1);
                        } finally {
                            try { page.context().offPage(closer); } catch (Exception ignored) {}
                        }

                        // 与单岗共用同一三态回执判定：仅在明确确认成功时写入已投并进入漏斗
                        ApplyOutcome outcome = evaluateApplyOutcome(page, applyBtn, clickedHandle, popupSawSuccess.get(), popupFailureReason.get());
                        if (hitSecurityVerify || isLimit) {
                            return -1;
                        }
                        if (outcome.state() == ApplyState.CONFIRMED_SUCCESS) {
                            if (pj.rowId() != null) {
                                zhilianService.markDeliveredById(pj.rowId());
                            } else if (pj.jobId() != null && !pj.jobId().isEmpty()) {
                                zhilianService.markDeliveredByJobId(pj.jobId());
                            }
                            deliveredCount++;
                        } else {
                            log.info("智联批量投递未确认成功（state={}，跳过标记已投）：{} - {}，原因：{}",
                                    outcome.state(), pj.companyName(), pj.jobTitle(), outcome.message());
                        }
                    } catch (Exception clickEx) {
                        log.warn("智联自动投递点击失败，跳过岗位 {}: {}", pj.jobTitle(), clickEx.getMessage());
                    }
                }
            }

            return limitCount;
        } catch (Exception e) {
            log.error("采集智联当前页失败", e);
            return -1;
        }
    }

    private void fetchDetailsWithinBudget(List<ZhilianJobDataEntity> candidates) {
        if (candidates == null || candidates.isEmpty() || page == null) return;
        int roundCap = config.getMonitorDetailClickLimit() != null
                ? config.getMonitorDetailClickLimit() : ZhilianConfig.DEFAULT_MONITOR_DETAIL_CLICK_LIMIT;
        int dailyCap = config.getMonitorDailyDetailLimit() != null
                ? config.getMonitorDailyDetailLimit() : ZhilianConfig.DEFAULT_MONITOR_DAILY_DETAIL_LIMIT;
        if (roundCap <= 0 || dailyCap <= 0) return;

        for (ZhilianJobDataEntity job : candidates) {
            if (shouldStop() || hitSecurityVerify) break;
            if (detailClickedCount >= roundCap) break;
            if (job.getId() == null || job.getJobLink() == null || job.getJobLink().isBlank()) continue;

            if (!zhilianService.reserveDetailAttempt(dailyCap)) break;
            detailClickedCount++;
            boolean updated = false;
            Page detailPage = null;
            try {
                detailPage = page.context().newPage();
                detailPage.navigate(job.getJobLink(), new Page.NavigateOptions()
                        .setTimeout(20_000)
                        .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                PlaywrightUtil.sleep(2);

                if (isSecurityOrLoginPage(detailPage)) {
                    log.warn("智联详情页触发验证/登录重定向，停止本轮详情补抓与自动投递");
                    hitSecurityVerify = true;
                    break;
                }

                updated = enrichDetailFromCurrentPage(detailPage, job.getId());
            } catch (Exception e) {
                log.debug("补抓智联岗位详情失败 (id={}): {}", job.getId(), e.getMessage());
            } finally {
                if (!updated && !hitSecurityVerify) {
                    try { zhilianService.touchDetailAttempted(job.getId()); } catch (Exception ignored) {}
                }
                if (detailPage != null) {
                    try { detailPage.close(); } catch (Exception ignored) {}
                }
            }
        }
    }

    private boolean enrichDetailFromCurrentPage(Page targetPage, Long rowId) {
        if (targetPage == null || rowId == null) return false;
        String jd = firstNonBlankText(targetPage,
                "div.describtion__detail-content",
                "div.job-detail__content",
                "div.pos-ul",
                "div[class*='describtion']");
        String addr = firstNonBlankText(targetPage,
                "span.job-address__content-text",
                "div.job-address__content",
                "p.work-addres");
        String intro = firstNonBlankText(targetPage,
                "div.company__description",
                "div.company-desc",
                "div[class*='company__intro']");
        String hrName = firstNonBlankText(targetPage,
                "h3.manager__detail-name",
                "div.manager__detail-name",
                "span.manager-name");
        String hrTitle = firstNonBlankText(targetPage,
                "div.manager__detail-info",
                "span.manager-title");
        List<String> labelList = collectPageTexts(targetPage,
                "div.describtion__skills-item, span.describtion__skills-item, div.highlights__content-item");
        String labelsJson = toJsonArray(labelList);

        if (isBlank(jd) && isBlank(addr) && isBlank(intro) && isBlank(hrName) && isBlank(labelsJson)) {
            return false;
        }
        zhilianService.updateDetailFields(rowId, jd, addr, intro, hrName, hrTitle, labelsJson);
        return true;
    }

    private ZhilianJobDataEntity extractCardEntity(Locator card) {
        String jobTitle = safeGetText(card, "a.jobinfo__name").trim();
        String jobLink = null;
        try {
            jobLink = card.locator("a.jobinfo__name").first().getAttribute("href");
        } catch (Exception ignored) {}
        if (jobLink != null && jobLink.startsWith("//")) {
            jobLink = "https:" + jobLink;
        }
        String jobId = extractJobIdFromLink(jobLink);
        if (isBlank(jobId) && isBlank(jobTitle)) {
            return null;
        }

        String salary = safeGetText(card, "p.jobinfo__salary").trim();
        String location = safeGetText(card, "div.jobinfo__other-info div.jobinfo__other-info-item > span").trim();
        if (location.isEmpty()) {
            location = safeGetText(card, "div.jobinfo__other-info-item:nth-child(1)").trim();
        }
        String experience = safeGetText(card, "div.jobinfo__other-info-item:nth-child(2)").trim();
        String degree = safeGetText(card, "div.jobinfo__other-info-item:nth-child(3)").trim();
        String companyName = safeGetText(card, "a.companyinfo__name, div.companyinfo__name").trim();

        List<String> companyTags = collectTexts(card, "div.companyinfo__tag > div, div.companyinfo__tag > span");
        String financingStage = null;
        String companyScale = null;
        String industry = null;
        for (String tag : companyTags) {
            if (tag.contains("人") || tag.matches(".*\\d+.*人.*")) {
                if (companyScale == null) companyScale = tag;
            } else if (tag.contains("上市") || tag.contains("国企") || tag.contains("民营") || tag.contains("外商")
                    || tag.contains("股份") || tag.contains("合资") || tag.contains("融资") || tag.contains("轮")) {
                if (financingStage == null) financingStage = tag;
            } else if (industry == null) {
                industry = tag;
            }
        }
        List<String> jobLabelList = collectTexts(card, "div.jobinfo__tag > div, div.jobinfo__tag > span");
        String jobLabelsJson = toJsonArray(jobLabelList);
        String hrText = safeGetText(card, "div.companyinfo__staff, div.jobinfo__hr").trim();

        ZhilianJobDataEntity entity = new ZhilianJobDataEntity();
        entity.setJobId(jobId);
        entity.setJobTitle(jobTitle);
        entity.setJobLink(jobLink);
        entity.setSalary(salary);
        entity.setLocation(location);
        entity.setExperience(experience);
        entity.setDegree(degree);
        entity.setCompanyName(companyName);
        entity.setIndustry(industry);
        entity.setCompanyScale(companyScale);
        entity.setFinancingStage(financingStage);
        if (!isBlank(jobLabelsJson)) entity.setJobLabels(jobLabelsJson);
        if (!hrText.isEmpty()) entity.setHrName(hrText);
        entity.setBusinessDistrict(extractDistrictFromLocation(location));
        entity.setDeliveryStatus("未投递");
        return entity;
    }

    private void handleSearchApiResponse(Response response) {
        if (response == null) return;
        try {
            String url = response.url();
            if (url == null) return;
            String lower = url.toLowerCase(Locale.ROOT);
            if (!lower.contains("zhaopin.com")) return;
            if (!lower.contains("search") && !lower.contains("position")) return;
            if (response.status() != 200) return;

            String contentType = response.headers().getOrDefault("content-type", "");
            if (!contentType.toLowerCase(Locale.ROOT).contains("json")) return;

            String body = response.text();
            Map<String, ZhilianJobDataEntity> parsed = parseSearchApiJson(body);
            if (!parsed.isEmpty()) {
                interceptedJobsById.putAll(parsed);
                log.debug("拦截到智联搜索 JSON：解析 {} 条岗位元数据", parsed.size());
            }
        } catch (Exception e) {
            log.debug("忽略非目标智联响应: {}", e.getMessage());
        }
    }

    /**
     * 解析智联搜索接口返回的 JSON 岗位列表（标签以 JSON 数组格式存储，直接供 10 维评分使用）。
     */
    public static Map<String, ZhilianJobDataEntity> parseSearchApiJson(String json) {
        Map<String, ZhilianJobDataEntity> out = new LinkedHashMap<>();
        if (json == null || json.isBlank()) return out;
        try {
            JsonNode root = OBJECT_MAPPER.readTree(json);
            JsonNode data = root.path("data");
            JsonNode list = data.path("list");
            if (!list.isArray()) list = data.path("positions");
            if (!list.isArray()) list = root.path("list");
            if (!list.isArray()) return out;

            for (JsonNode item : list) {
                if (item == null || !item.isObject()) continue;
                String jobId = firstText(item, "number", "positionNumber", "jobId");
                String jobLink = firstText(item, "positionURL", "positionUrl", "url");
                if (isBlank(jobId) && !isBlank(jobLink)) {
                    jobId = extractJobIdFromLinkStatic(jobLink);
                }
                String title = firstText(item, "name", "jobTitle", "positionName");
                if (isBlank(jobId) || isBlank(title)) continue;

                ZhilianJobDataEntity e = new ZhilianJobDataEntity();
                e.setJobId(jobId.trim());
                e.setJobTitle(title.trim());
                if (!isBlank(jobLink)) {
                    e.setJobLink(jobLink.startsWith("//") ? "https:" + jobLink : jobLink.trim());
                }
                e.setSalary(firstText(item, "salary60", "salaryReal", "salary"));

                String workCity = firstText(item, "workCity", "cityName");
                String district = firstText(item, "cityDistrict", "districtName");
                String street = firstText(item, "streetName", "businessArea");
                String loc = joinNonBlank("·", workCity, district, street);
                if (!loc.isEmpty()) e.setLocation(loc);
                if (!isBlank(district)) e.setBusinessDistrict(district.trim());

                e.setExperience(extractNamedOrText(item, "workingExp", "workExperience"));
                e.setDegree(extractNamedOrText(item, "education", "eduLevel"));
                e.setCompanyName(firstText(item, "companyName", "company.name"));
                e.setIndustry(firstText(item, "industryName", "industry"));
                e.setCompanyScale(extractNamedOrText(item, "companySize", "companyScale"));
                e.setFinancingStage(extractNamedOrText(item, "property", "financingStage"));
                e.setJobDescription(firstText(item, "jobSummary", "positionDesc", "jobDescription"));

                LinkedHashSet<String> labels = new LinkedHashSet<>();
                collectStringArray(item.path("welfareTagList"), labels);
                collectStringArray(item.path("jobSkillTags"), labels);
                collectStringArray(item.path("skillLabel"), labels);
                if (!labels.isEmpty()) {
                    e.setJobLabels(toJsonArray(labels));
                }

                JsonNode staff = item.path("staffCard");
                if (staff.isObject()) {
                    e.setHrName(firstText(staff, "staffName", "name"));
                    e.setHrTitle(firstText(staff, "hrJob", "title"));
                    String online = firstText(staff, "hrOnlineState", "activeStatus");
                    if (!isBlank(online)) e.setHrActiveStatus(online);
                }

                out.put(e.getJobId(), e);
            }
        } catch (Exception e) {
            log.debug("解析智联搜索 JSON 失败: {}", e.getMessage());
        }
        return out;
    }

    private static void mergeEnrichedFields(ZhilianJobDataEntity target, ZhilianJobDataEntity source) {
        if (target == null || source == null) return;
        if (isBlank(target.getSalary()) && !isBlank(source.getSalary())) target.setSalary(source.getSalary());
        if (isBlank(target.getJobLink()) && !isBlank(source.getJobLink())) target.setJobLink(source.getJobLink());
        if (isBlank(target.getLocation()) && !isBlank(source.getLocation())) target.setLocation(source.getLocation());
        if (isBlank(target.getBusinessDistrict()) && !isBlank(source.getBusinessDistrict())) target.setBusinessDistrict(source.getBusinessDistrict());
        if (isBlank(target.getExperience()) && !isBlank(source.getExperience())) target.setExperience(source.getExperience());
        if (isBlank(target.getDegree()) && !isBlank(source.getDegree())) target.setDegree(source.getDegree());
        if (isBlank(target.getCompanyName()) && !isBlank(source.getCompanyName())) target.setCompanyName(source.getCompanyName());
        if (!isBlank(source.getIndustry())) target.setIndustry(source.getIndustry());
        if (!isBlank(source.getCompanyScale())) target.setCompanyScale(source.getCompanyScale());
        if (!isBlank(source.getFinancingStage())) target.setFinancingStage(source.getFinancingStage());
        if (!isBlank(source.getJobDescription()) && isBlank(target.getJobDescription())) {
            target.setJobDescription(source.getJobDescription());
        }
        if (!isBlank(source.getJobLabels())) {
            LinkedHashSet<String> merged = new LinkedHashSet<>();
            merged.addAll(com.zeqi.application.scoring.service.PreScreenScoringService.parseStringList(target.getJobLabels()));
            merged.addAll(com.zeqi.application.scoring.service.PreScreenScoringService.parseStringList(source.getJobLabels()));
            if (!merged.isEmpty()) {
                target.setJobLabels(toJsonArray(merged));
            }
        }
        if (!isBlank(source.getHrName())) target.setHrName(source.getHrName());
        if (!isBlank(source.getHrTitle())) target.setHrTitle(source.getHrTitle());
        if (!isBlank(source.getHrActiveStatus())) target.setHrActiveStatus(source.getHrActiveStatus());
    }

    public static String toJsonArray(Collection<String> items) {
        if (items == null || items.isEmpty()) return null;
        LinkedHashSet<String> clean = new LinkedHashSet<>();
        for (String it : items) {
            if (it != null && !it.trim().isEmpty()) clean.add(it.trim());
        }
        if (clean.isEmpty()) return null;
        try {
            return OBJECT_MAPPER.writeValueAsString(new ArrayList<>(clean));
        } catch (Exception e) {
            return null;
        }
    }

    private Locator findDetailApplyButton(Page targetPage) {
        String[] selectors = new String[] {
                "button.summary-plane__action",
                "a.a-job-apply-button",
                "button.collect-and-apply__btn",
                "button:has-text('申请职位')",
                "button:has-text('立即投递')",
                "a:has-text('申请职位')",
                "a:has-text('立即投递')"
        };
        for (String sel : selectors) {
            try {
                Locator loc = targetPage.locator(sel).first();
                if (loc.count() > 0 && isVisibleSafe(loc)) {
                    return loc;
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private boolean isSecurityOrLoginPage(Page targetPage) {
        try {
            String rawUrl = safeUrl(targetPage);
            int q = rawUrl.indexOf('?');
            int h = rawUrl.indexOf('#');
            int cut = rawUrl.length();
            if (q >= 0 && q < cut) cut = q;
            if (h >= 0 && h < cut) cut = h;
            String hostAndPath = rawUrl.substring(0, cut).toLowerCase(Locale.ROOT);
            if (hostAndPath.contains("passport.zhaopin.com") || hostAndPath.contains("login.zhaopin.com") || hostAndPath.contains("verify")) {
                return true;
            }
            Locator captcha = targetPage.locator("div[class*='captcha'], div[class*='nc_wrapper'], iframe[src*='captcha']").first();
            return captcha.count() > 0 && isVisibleSafe(captcha);
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean checkIsLimit() {
        try {
            Locator result = page.locator("//div[@class='a-job-apply-workflow']");
            if (result.count() > 0) {
                String text = result.textContent();
                if (text != null && text.contains("达到上限")) {
                    log.info("智联今日投递已达上限！");
                    isLimit = true;
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private String buildBaseUrl(int pageNum) {
        String cityCode = (config != null && !isBlank(config.getCityCode())) ? config.getCityCode().trim() : "0";
        String salary = (config != null && !isBlank(config.getSalary())) ? config.getSalary().trim() : "0";
        StringBuilder url = new StringBuilder(HOME_URL);
        url.append("jl").append(cityCode).append("/");
        url.append("p").append(pageNum).append("?");
        url.append(JobUtils.appendParam("sl", salary));
        return url.toString();
    }

    private Locator findKeywordInput() {
        String[] candidates = new String[] {
                "input[placeholder*='职位']",
                "input[placeholder*='公司']",
                "input[name='kw']",
                "input[type='text']",
                "input[class*='search'], input[class*='sou'], input[class*='input']"
        };
        for (String sel : candidates) {
            try {
                Locator lc = page.locator(sel);
                if (lc != null && lc.count() > 0) {
                    return lc.first();
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private boolean isNextDisabled() {
        try {
            Locator nextBtn = page.locator("a.soupager__btn:has-text(\"下一页\")");
            if (nextBtn.count() == 0) return true;
            String cls = nextBtn.first().getAttribute("class");
            String disabledAttr = nextBtn.first().getAttribute("disabled");
            if (cls != null && cls.contains("soupager__btn--disable")) return true;
            return disabledAttr != null && ("disabled".equalsIgnoreCase(disabledAttr) || "true".equalsIgnoreCase(disabledAttr));
        } catch (Exception e) {
            return false;
        }
    }

    private String extractJobIdFromLink(String link) {
        return extractJobIdFromLinkStatic(link);
    }

    public static String extractJobIdFromLinkStatic(String link) {
        if (link == null || link.isBlank()) return null;
        try {
            int i = link.indexOf("jobdetail/");
            int j = link.lastIndexOf(".htm");
            if (i >= 0 && j > i) {
                return link.substring(i + "jobdetail/".length(), j).trim();
            }
            int slash = link.lastIndexOf('/');
            int dot = link.lastIndexOf(".htm");
            if (slash >= 0 && dot > slash) {
                return link.substring(slash + 1, dot).trim();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static String extractDistrictFromLocation(String location) {
        if (isBlank(location)) return null;
        String[] parts = location.split("[·•・\\-\\s/]+");
        return parts.length >= 2 ? parts[1].trim() : null;
    }

    private static String firstText(JsonNode node, String... paths) {
        for (String p : paths) {
            JsonNode cur = node;
            for (String seg : p.split("\\.")) {
                if (cur == null) break;
                cur = cur.path(seg);
            }
            if (cur != null && cur.isValueNode()) {
                String v = cur.asText("").trim();
                if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
            }
        }
        return null;
    }

    private static String extractNamedOrText(JsonNode node, String... keys) {
        for (String key : keys) {
            JsonNode child = node.path(key);
            if (child.isObject()) {
                String name = child.path("name").asText("").trim();
                if (!name.isEmpty()) return name;
            } else if (child.isValueNode()) {
                String v = child.asText("").trim();
                if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
            }
        }
        return null;
    }

    private static void collectStringArray(JsonNode arr, Set<String> out) {
        if (arr == null || !arr.isArray()) return;
        for (JsonNode n : arr) {
            String v = n.isObject() ? n.path("value").asText(n.path("name").asText("")).trim() : n.asText("").trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) out.add(v);
        }
    }

    private static String joinNonBlank(String sep, String... parts) {
        List<String> valid = new ArrayList<>();
        for (String p : parts) {
            if (!isBlank(p)) valid.add(p.trim());
        }
        return String.join(sep, valid);
    }

    private String safeGetText(Locator parent, String selector) {
        try {
            Locator element = parent.locator(selector);
            if (element.count() > 0) {
                String t = element.first().textContent();
                return t == null ? "" : t;
            }
        } catch (Exception ignored) {}
        return "";
    }

    private List<String> collectTexts(Locator parent, String selector) {
        List<String> out = new ArrayList<>();
        try {
            Locator els = parent.locator(selector);
            int n = Math.min(els.count(), 12);
            for (int i = 0; i < n; i++) {
                String t = els.nth(i).textContent();
                if (t != null && !t.trim().isEmpty()) out.add(t.trim());
            }
        } catch (Exception ignored) {}
        return out;
    }

    private List<String> collectPageTexts(Page targetPage, String selector) {
        List<String> out = new ArrayList<>();
        try {
            Locator els = targetPage.locator(selector);
            int n = Math.min(els.count(), 15);
            for (int i = 0; i < n; i++) {
                String t = els.nth(i).textContent();
                if (t != null && !t.trim().isEmpty()) out.add(t.trim());
            }
        } catch (Exception ignored) {}
        return out;
    }

    private String firstNonBlankText(Page targetPage, String... selectors) {
        for (String sel : selectors) {
            try {
                Locator el = targetPage.locator(sel).first();
                if (el.count() > 0) {
                    String txt = el.textContent();
                    if (txt != null && !txt.trim().isEmpty()) {
                        return txt.trim();
                    }
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private boolean isVisibleSafe(Locator loc) {
        try {
            return loc.isVisible();
        } catch (Exception e) {
            return false;
        }
    }

    private String safeUrl(Page p) {
        try {
            return p.url() != null ? p.url() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private boolean isConfigAutoDeliverEnabled() {
        return config != null && Boolean.TRUE.equals(config.getAutoDeliver());
    }

    private static String safeDeliveryStatus(ZhilianJobDataEntity e) {
        return (e != null && e.getDeliveryStatus() != null && !e.getDeliveryStatus().isBlank())
                ? e.getDeliveryStatus() : "未投递";
    }

    private RunSummary buildSummary() {
        return new RunSummary(
                scannedCount,
                newJobCount,
                newJobCount,
                deliveredCount,
                listRefreshedCount,
                detailClickedCount,
                changeDetectedCount,
                hitSecurityVerify,
                isLimit,
                stoppedByUser,
                new ArrayList<>(newJobIds)
        );
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }

    private String formatDuration(long millis) {
        long seconds = millis / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;
        if (hours > 0) return String.format("%d小时%d分钟", hours, minutes % 60);
        if (minutes > 0) return String.format("%d分钟%d秒", minutes, seconds % 60);
        return String.format("%d秒", seconds);
    }

    private void sendProgress(String message, Integer current, Integer total) {
        if (progressCallback != null) {
            progressCallback.accept(message, current, total);
        }
    }

    private boolean shouldStop() {
        return shouldStopCallback != null && Boolean.TRUE.equals(shouldStopCallback.get());
    }
}
