package com.zeqi.worker.job51;

import com.zeqi.application.entity.Job51Entity;
import com.zeqi.application.service.Job51Service;
import com.zeqi.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.ElementHandle;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.TimeoutError;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 51job 三态申请回执、主操作区隔离、风控 URL 判定、卡片核验与滚动后停止竞态离线回归测试。
 */
class Job51ApplyReceiptTest {

    private static Locator emptyLocator() {
        Locator loc = mock(Locator.class);
        when(loc.first()).thenReturn(loc);
        when(loc.count()).thenReturn(0);
        when(loc.isVisible()).thenReturn(false);
        return loc;
    }

    private static Locator visibleLocator(String text, String cssClass) {
        Locator loc = mock(Locator.class);
        when(loc.first()).thenReturn(loc);
        when(loc.nth(0)).thenReturn(loc);
        when(loc.count()).thenReturn(1);
        when(loc.isVisible()).thenReturn(true);
        when(loc.textContent()).thenReturn(text);
        when(loc.getAttribute("class")).thenReturn(cssClass);
        return loc;
    }

    @Test
    void ignoresHiddenPreferredCardFamilyWhenLegacyCardsAreVisible() {
        Page page = mock(Page.class);
        Locator hidden = mock(Locator.class);
        Locator empty = emptyLocator();
        Locator legacy = visibleLocator("测试岗位", "e");
        when(legacy.getAttribute("data-jobid")).thenReturn("702");
        when(page.locator(anyString())).thenReturn(empty);
        when(page.locator("div.joblist-item")).thenReturn(hidden);
        when(page.locator("div.j_joblist > div.e:visible")).thenReturn(legacy);

        Job51 worker = new Job51(mock(Job51Service.class));
        worker.setPage(page);
        assertSame(legacy, worker.resolveCardLocator());
    }

    @Test
    void requiresEvidenceThatTheRequestedPageActuallyLoaded() {
        assertFalse(Job51.isConfirmedPageChange(2, 1, 101L, 101L, false));
        assertFalse(Job51.isConfirmedPageChange(2, 2, 101L, 101L, false));
        assertFalse(Job51.isConfirmedPageChange(2, 3, 101L, 301L, true));
        assertTrue(Job51.isConfirmedPageChange(2, 2, 101L, 201L, false));
        assertTrue(Job51.isConfirmedPageChange(2, null, 101L, 201L, false));
        assertTrue(Job51.isConfirmedPageChange(2, 2, 101L, 101L, true));
    }

    @Test
    void retriesClickTimeoutAndAcceptsMissingApiResponseAfterCardsChange() {
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        Locator jumpInput = visibleLocator("", "");
        Locator card = visibleLocator("测试岗位", "joblist-item");
        when(page.url()).thenReturn("https://we.51job.com/pc/search");
        when(page.locator(anyString())).thenReturn(empty);
        when(page.locator("#jump_page")).thenReturn(jumpInput);
        when(page.locator("div.joblist-item:visible")).thenReturn(card);
        when(card.getAttribute("data-jobid")).thenReturn("101");
        doThrow(new TimeoutError("click timed out")).doNothing().when(jumpInput).click();
        doAnswer(inv -> {
            when(card.getAttribute("data-jobid")).thenReturn("201");
            return null;
        }).when(jumpInput).press("Enter");
        when(page.waitForResponse(ArgumentMatchers.<Predicate<Response>>any(),
                any(Page.WaitForResponseOptions.class), any(Runnable.class)))
                .thenAnswer(inv -> {
                    inv.getArgument(2, Runnable.class).run();
                    throw new TimeoutError("response timed out");
                });

        Job51 worker = new Job51(mock(Job51Service.class));
        worker.setPage(page);
        try (var delays = mockStatic(PlaywrightUtil.class)) {
            assertTrue(Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(worker, "jumpToPage", 2)));
        }
        verify(jumpInput, times(2)).click();
        verify(jumpInput).press("Enter");
    }

    @Test
    void unrelatedFavoriteToastAndZeroSuccessDialogReturnUnconfirmed() {
        Job51Service svc = mock(Job51Service.class);
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.url()).thenReturn("https://we.51job.com/pc/jobdetail?jobId=150001");
        when(page.locator(anyString())).thenReturn(empty);

        Locator favToast = visibleLocator("收藏成功", "el-message");
        when(page.locator(argThat(s -> s != null && s.contains(".el-message") && !s.contains("申请成功"))))
                .thenReturn(favToast);
        Locator applyBtn = visibleLocator("申请职位", "apply-btn");

        Job51 worker = new Job51(svc);
        worker.setPage(page);
        worker.setConfig(new Job51Config());

        assertEquals(Job51.ApplyState.UNCONFIRMED, worker.evaluateApplyOutcome(page, applyBtn).state());

        // 弹窗提示「投递成功 0 个，未投递 1 个」绝不能判为成功
        Locator zeroDialog = visibleLocator("投递成功 0 个，未投递 1 个", "el-dialog__body");
        when(page.locator(argThat(s -> s != null && s.contains(".el-dialog__body") && !s.contains("[role='alert']")))).thenReturn(zeroDialog);
        assertEquals(Job51.ApplyState.UNCONFIRMED, worker.evaluateApplyOutcome(page, applyBtn).state());
    }

    @Test
    void mutatedHandleAndPositiveSuccessDialogConfirmSuccessAndFailuresReject() {
        Job51Service svc = mock(Job51Service.class);
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.url()).thenReturn("https://we.51job.com/pc/jobdetail?jobId=150002");
        when(page.locator(anyString())).thenReturn(empty);

        Job51 worker = new Job51(svc);
        worker.setPage(page);
        worker.setConfig(new Job51Config());

        // 1. 原按钮 Locator 失效，但点击前绑定的 ElementHandle 已变为「已申请」
        ElementHandle appliedHandle = mock(ElementHandle.class);
        when(appliedHandle.textContent()).thenReturn("已申请");
        assertEquals(
                Job51.ApplyState.CONFIRMED_SUCCESS,
                worker.evaluateApplyOutcome(page, empty, appliedHandle, null).state()
        );

        // 2. 弹窗提示「投递成功 1 个」
        Locator okDialog = visibleLocator("投递成功 1 个，未投递 0 个", "el-dialog__body");
        when(page.locator(argThat(s -> s != null && s.contains(".el-dialog__body") && !s.contains("[role='alert']")))).thenReturn(okDialog);
        Locator applyBtn = visibleLocator("申请职位", "apply-btn");
        assertEquals(Job51.ApplyState.CONFIRMED_SUCCESS, worker.evaluateApplyOutcome(page, applyBtn).state());

        // 3. 明确失败弹窗：需要到企业招聘平台单独申请
        Locator extErr = visibleLocator("该职位需要到企业招聘平台单独申请", "el-dialog__body");
        when(page.locator(argThat(s -> s != null && s.contains("[role='alert']") && s.contains(".el-dialog__body")))).thenReturn(extErr);
        Job51.ApplyOutcome failOutcome = worker.evaluateApplyOutcome(page, applyBtn);
        assertEquals(Job51.ApplyState.EXPLICIT_FAILURE, failOutcome.state());
        assertTrue(failOutcome.message().contains("单独申请"));
    }

    @Test
    void sidebarAppliedButtonDoesNotTriggerFalsePreDeliveryAndQueryVerifyIsIgnored() {
        Job51Service svc = mock(Job51Service.class);
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);
        when(page.url()).thenReturn("https://we.51job.com/pc/search?jobArea=020000&keyword=verify");

        Job51 worker = new Job51(svc);
        worker.setPage(page);
        worker.setConfig(new Job51Config());

        assertFalse(worker.isSecurityOrLoginPage(page), "query 中的 keyword=verify 不得误报风控");

        when(page.url()).thenReturn("https://login.51job.com/login.php");
        assertTrue(worker.isSecurityOrLoginPage(page));

        // 详情页没有命中主操作区时，侧栏普通「已申请」按钮绝不能在点击前把当前岗标为已投
        when(page.url()).thenReturn("https://we.51job.com/pc/jobdetail?jobId=150005");
        Locator sidebarApplied = visibleLocator("已申请", "btn");
        when(page.locator(argThat(s -> s != null && s.contains("button:has-text('已申请')")))).thenReturn(sidebarApplied);
        Locator mainApplyBtn = visibleLocator("申请职位", "apply-btn");
        when(page.locator("button:has-text('申请职位')")).thenReturn(mainApplyBtn);

        Job51Entity job = new Job51Entity();
        job.setJobId(150005L);
        job.setJobTitle("后端架构师");
        job.setCompName("测试公司");
        job.setJobLink("https://we.51job.com/pc/jobdetail?jobId=150005");
        job.setDelivered(0);
        job.setDeliveryStatus("未投递");

        Job51.SingleDeliverResult res = worker.deliverSingleJob(job);
        verify(mainApplyBtn, times(1)).click(any());
        verify(svc, times(1)).recordDeliverAttempt();
        verify(svc, never()).syncAlreadyDelivered(anyLong());
        verify(svc, never()).markDelivered(anyLong());
        assertEquals("待核对", res.deliveryStatus());
    }

    @Test
    void resolveVerifiedCardMatchesReorderedDomAndStopDuringScrollBlocksClick() {
        Job51Service svc = mock(Job51Service.class);
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        // 1. 重排后的 DOM 卡片身份核验
        Locator cards = mock(Locator.class);
        Locator missingIdCard = mock(Locator.class);
        Locator card702 = mock(Locator.class);
        when(missingIdCard.locator(anyString())).thenReturn(empty);
        when(missingIdCard.getAttribute(anyString())).thenReturn(null);
        when(card702.locator(anyString())).thenReturn(empty);
        when(card702.getAttribute("data-jobid")).thenReturn("702");
        when(cards.count()).thenReturn(2);
        when(cards.nth(0)).thenReturn(missingIdCard);
        when(cards.nth(1)).thenReturn(card702);
        when(page.locator(argThat(s -> s != null && s.contains("div.joblist-item")))).thenReturn(cards);

        Job51 worker = new Job51(svc);
        worker.setPage(page);
        worker.setConfig(new Job51Config());

        assertSame(card702, worker.resolveVerifiedCardForJob(0, 702L));
        assertNull(worker.resolveVerifiedCardForJob(0, 999L));

        // 2. 滚动期间收到停止信号，绝不调用 recordDeliverAttempt() 或 click()
        when(page.url()).thenReturn("https://we.51job.com/pc/jobdetail?jobId=150006");
        AtomicBoolean stop = new AtomicBoolean(false);
        Locator applyBtn = visibleLocator("申请职位", "apply-btn");
        doAnswer(inv -> {
            stop.set(true);
            return null;
        }).when(applyBtn).scrollIntoViewIfNeeded();
        when(page.locator("button:has-text('申请职位')")).thenReturn(applyBtn);
        worker.setShouldStopCallback(stop::get);

        Job51Entity job = new Job51Entity();
        job.setJobId(150006L);
        job.setJobTitle("Java开发");
        job.setCompName("测试科技");
        job.setJobLink("https://we.51job.com/pc/jobdetail?jobId=150006");
        job.setDelivered(0);
        job.setDeliveryStatus("未投递");

        Job51.SingleDeliverResult res = worker.deliverSingleJob(job);
        assertFalse(res.success());
        verify(applyBtn, times(1)).scrollIntoViewIfNeeded();
        verify(applyBtn, never()).click(any());
        verify(svc, never()).recordDeliverAttempt();
        verify(svc, never()).markDelivered(anyLong());
    }

    @Test
    void detailRedirectToDifferentJobBlocksDeliveryAndZeroCountToastIsNotConfirmed() {
        Job51Service svc = mock(Job51Service.class);
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        // 1. 请求岗位 150010，但页面跳转到了岗位 150999 -> 绝不能写入 JD 或点击申请，更不得标已投
        when(page.url()).thenReturn("https://we.51job.com/pc/jobdetail?jobId=150999");
        Locator applyBtn = visibleLocator("申请职位", "apply-btn");
        when(page.locator("button:has-text('申请职位')")).thenReturn(applyBtn);

        Job51 worker = new Job51(svc);
        worker.setPage(page);
        worker.setConfig(new Job51Config());

        Job51Entity jobA = new Job51Entity();
        jobA.setJobId(150010L);
        jobA.setJobTitle("岗位 A");
        jobA.setCompName("测试公司");
        jobA.setJobLink("https://we.51job.com/pc/jobdetail?jobId=150010");
        jobA.setDelivered(0);
        jobA.setDeliveryStatus("未投递");

        Job51.SingleDeliverResult redirected = worker.deliverSingleJob(jobA);
        assertFalse(redirected.success());
        assertEquals("未投递", redirected.deliveryStatus());
        verify(applyBtn, never()).click(any());
        verify(svc, never()).updateDetailFields(anyLong(), any(), any(), any(), any());
        verify(svc, never()).markDelivered(anyLong());
        verify(svc, never()).recordDeliverAttempt();

        // 2. 可见 toast 显示「投递成功 0 个」绝不能判定为成功；「投递成功 1 个」才判定成功
        assertFalse(Job51.isPositiveApplySuccessText("投递成功 0 个"));
        assertFalse(Job51.isPositiveApplySuccessText("申请成功0份"));
        assertFalse(Job51.isPositiveApplySuccessText("0 个投递成功，未投递 1 个"));
        assertFalse(Job51.isPositiveApplySuccessText("未申请成功 1 份"));
        assertFalse(Job51.isPositiveApplySuccessText("投递成功了 0 个"));
        assertFalse(Job51.isPositiveApplySuccessText("申请成功：共 0 份"));
        assertTrue(Job51.isPositiveApplySuccessText("投递成功 1 个"));
        assertTrue(Job51.isPositiveApplySuccessText("2 份申请成功，未投递 1 个"));
        assertTrue(Job51.isPositiveApplySuccessText("申请成功"));

        when(page.url()).thenReturn("https://we.51job.com/pc/jobdetail?jobId=150010");
        Locator zeroToast = visibleLocator("0 个投递成功，未投递 1 个", "el-message");
        when(page.locator(".el-message, .el-notification, [class*='toast']")).thenReturn(zeroToast);
        assertEquals(Job51.ApplyState.UNCONFIRMED, worker.evaluateApplyOutcome(page, applyBtn).state());

        Locator okToast = visibleLocator("投递成功 1 个", "el-message");
        when(page.locator(".el-message, .el-notification, [class*='toast']")).thenReturn(okToast);
        assertEquals(Job51.ApplyState.CONFIRMED_SUCCESS, worker.evaluateApplyOutcome(page, applyBtn).state());
    }

    @Test
    void applyConfirmationDialogIsConfirmedBeforeReceiptAndNavigationTimeoutMarksFailure() {
        Job51Service svc = mock(Job51Service.class);
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);
        when(page.url()).thenReturn("https://we.51job.com/pc/jobdetail?jobId=150020");

        // 1. 点击申请后弹出二次确认框 -> 确认按钮在回执判定前点击并随后收到「投递成功 1 个」回执
        AtomicBoolean confirmed = new AtomicBoolean(false);
        Locator applyBtn = visibleLocator("申请职位", "apply-btn");
        ElementHandle boundApplyButton = mock(ElementHandle.class);
        when(applyBtn.elementHandle(any(Locator.ElementHandleOptions.class))).thenReturn(boundApplyButton);
        when(page.locator("button:has-text('申请职位')")).thenReturn(applyBtn);

        Locator settingsDialog = visibleLocator("是否修改投递设置？", "el-dialog");
        Locator settingsButton = visibleLocator("确定", "el-button--primary");
        when(settingsDialog.locator(anyString())).thenReturn(empty);
        when(settingsDialog.locator(contains("确定"))).thenReturn(settingsButton);

        Locator confirmDialog = visibleLocator("确认投递默认简历到该职位？", "el-dialog");
        when(confirmDialog.isVisible()).thenAnswer(inv -> !confirmed.get());
        Locator confirmBtn = visibleLocator("确定", "el-button--primary");
        doAnswer(inv -> {
            confirmed.set(true);
            return null;
        }).when(confirmBtn).click(any());
        when(confirmDialog.locator(anyString())).thenReturn(empty);
        when(confirmDialog.locator(contains("确定"))).thenReturn(confirmBtn);

        Locator dialogs = mock(Locator.class);
        when(dialogs.count()).thenReturn(2);
        when(dialogs.nth(0)).thenReturn(settingsDialog);
        when(dialogs.nth(1)).thenReturn(confirmDialog);
        when(page.locator(".el-dialog, .el-message-box, [role='dialog']")).thenReturn(dialogs);

        Locator successToast = mock(Locator.class);
        when(successToast.count()).thenAnswer(inv -> confirmed.get() ? 1 : 0);
        when(successToast.nth(0)).thenReturn(successToast);
        when(successToast.isVisible()).thenAnswer(inv -> confirmed.get());
        when(successToast.textContent()).thenReturn("投递成功 1 个");
        when(page.locator(".el-message, .el-notification, [class*='toast']")).thenReturn(successToast);

        Job51 worker = new Job51(svc);
        worker.setPage(page);
        worker.setConfig(new Job51Config());

        Job51Entity job = new Job51Entity();
        job.setJobId(150020L);
        job.setJobTitle("高级开发");
        job.setCompName("演示科技");
        job.setJobLink("https://we.51job.com/pc/jobdetail?jobId=150020");
        job.setDelivered(0);
        job.setDeliveryStatus("未投递");

        Job51.SingleDeliverResult res = worker.deliverSingleJob(job);
        assertTrue(confirmed.get(), "二次确认弹窗应在回执判定前完成确认");
        assertTrue(res.success());
        assertEquals("已投递", res.deliveryStatus());
        verify(boundApplyButton).scrollIntoViewIfNeeded();
        verify(boundApplyButton).click(any(ElementHandle.ClickOptions.class));
        verify(applyBtn, never()).click(any());
        verify(settingsButton, never()).click(any());
        verify(svc, times(1)).markDelivered(150020L);

        // 2. 搜索页导航超时应写入 failedKeywordCount 与 lastError，而非伪装为正常 0 岗完成
        Page timeoutPage = mock(Page.class);
        when(timeoutPage.navigate(anyString(), any())).thenThrow(new RuntimeException("Timeout 30000ms exceeded"));
        Job51 scanWorker = new Job51(svc);
        Job51Config cfg = new Job51Config();
        cfg.setKeywords(java.util.List.of("Java"));
        cfg.setAutoDeliver(false);
        scanWorker.setPage(timeoutPage);
        scanWorker.setConfig(cfg);
        scanWorker.prepare();

        Job51.RunSummary summary = scanWorker.execute(Job51.ExecutionMode.MONITOR_SCAN, false);
        assertEquals(0, summary.scannedCount());
        assertEquals(1, summary.failedKeywordCount());
        assertNotNull(summary.lastError());
        assertTrue(summary.lastError().contains("Timeout"));
    }

    @Test
    void singleCardCheckboxSubmitAbortsWhenStaleSelectionCannotBeCleared() throws Exception {
        Job51Service svc = mock(Job51Service.class);
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        // 模拟页面已有 1 个残留勾选且清除后仍然存在 -> 单卡投递前核验必须直接中止，绝不点击批量按钮或扣额度
        Locator staleChecked = mock(Locator.class);
        when(staleChecked.count()).thenReturn(1);
        when(page.locator("div.ick.on")).thenReturn(staleChecked);

        Locator batchBtns = mock(Locator.class);
        Locator batchBtn = mock(Locator.class);
        when(batchBtns.count()).thenReturn(2);
        when(batchBtns.nth(1)).thenReturn(batchBtn);
        when(page.locator("div.tabs_in button.p_but")).thenReturn(batchBtns);

        Locator currentCard = mock(Locator.class);
        Locator cardCheckbox = visibleLocator("", "ick");
        when(currentCard.locator("div.ick")).thenReturn(cardCheckbox);
        when(currentCard.getAttribute("data-jobid")).thenReturn("150030");

        Job51 worker = new Job51(svc);
        worker.setPage(page);
        worker.setConfig(new Job51Config());

        Class<?> pageJobClass = Class.forName("com.zeqi.worker.job51.Job51$PageJob");
        var ctor = pageJobClass.getDeclaredConstructor(int.class, Long.class, String.class, String.class, String.class, boolean.class, boolean.class);
        ctor.setAccessible(true);
        Object pj = ctor.newInstance(0, 150030L, "后端开发", "测试科技", "未投递", false, true);

        var method = Job51.class.getDeclaredMethod("applySingleVerifiedCheckboxCard", Locator.class, pageJobClass, int.class);
        method.setAccessible(true);
        boolean submitted = (boolean) method.invoke(worker, currentCard, pj, 30);

        assertFalse(submitted, "旧勾选未能清空时必须中止单卡投递");
        verify(batchBtn, never()).click(any());
        verify(svc, never()).reserveDeliverAttempt(anyInt());
        verify(svc, never()).markDelivered(anyLong());

        // 选中集合在额度预留后发生变化时，即使首次核验成功也必须取消提交。
        when(staleChecked.count()).thenReturn(0, 1, 2);
        Locator targetChecked = visibleLocator("", "ick on");
        when(currentCard.locator("div.ick.on")).thenReturn(targetChecked);
        when(svc.reserveDeliverAttempt(30)).thenReturn(true);

        assertFalse((boolean) method.invoke(worker, currentCard, pj, 30));
        verify(svc).reserveDeliverAttempt(30);
        verify(batchBtn, never()).click(any());
        verify(svc, never()).markDelivered(anyLong());
    }
}
