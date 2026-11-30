package com.zeqi.worker.zhilian;

import com.zeqi.application.entity.ZhilianJobDataEntity;
import com.zeqi.application.service.ZhilianService;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.ElementHandle;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 智联三态投递回执与滚动停止竞态离线回归测试：
 * 1. 页面存在无关「收藏成功」提示时，不误判为已投递；
 * 2. 申请按钮变为「已申请」时，侧栏常驻「完善简历」提示不会反判失败；
 * 3. 弹窗明确提示「简历不完整，无法申请」时返回明确失败，绝不标记已投；
 * 4. 滚动定位按钮期间收到停止请求时，绝不继续执行 click()。
 */
class ZhilianApplyReceiptTest {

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
    void unrelatedFavoriteSuccessToastIsNotMisclassifiedAsApplied() {
        ZhilianService svc = mock(ZhilianService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://jobs.zhaopin.com/CC123.htm");
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        // 模拟存在普通 toast「收藏成功」（不包含「申请成功/投递成功」），且按钮仍为「申请职位」
        Locator favToast = visibleLocator("收藏成功", "zp-toast");
        when(page.locator(argThat(s -> s != null && s.contains("[class*='toast']") && !s.contains("申请成功"))))
                .thenReturn(favToast);
        Locator applyBtn = visibleLocator("申请职位", "summary-plane__action");

        ZhiLian worker = new ZhiLian(svc);
        worker.setPage(page);
        worker.setConfig(new ZhilianConfig());

        ZhiLian.ApplyOutcome outcome = worker.evaluateApplyOutcome(page, applyBtn, false, null);
        assertEquals(ZhiLian.ApplyState.UNCONFIRMED, outcome.state(),
                "无关的「收藏成功」提示绝不能误判为已投递，应返回待核对状态");
    }

    @Test
    void sidebarResumePromptDoesNotOverrideConfirmedAppliedButton() {
        ZhilianService svc = mock(ZhilianService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://jobs.zhaopin.com/CC124.htm");
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        // 申请按钮自身已切换为「已申请」（模拟文本型 Locator 失效 count=0，但稳定 ElementHandle 读到「已申请」）
        Locator staleBtnLocator = emptyLocator();
        ElementHandle appliedHandle = mock(ElementHandle.class);
        when(appliedHandle.textContent()).thenReturn("已申请");

        ZhiLian worker = new ZhiLian(svc);
        worker.setPage(page);
        worker.setConfig(new ZhilianConfig());

        ZhiLian.ApplyOutcome outcome = worker.evaluateApplyOutcome(page, staleBtnLocator, appliedHandle, false, null);
        assertEquals(ZhiLian.ApplyState.CONFIRMED_SUCCESS, outcome.state(),
                "申请按钮文案从「申请职位」变为「已申请」后，应通过稳定 DOM 句柄准确判为 CONFIRMED_SUCCESS");
    }

    @Test
    void modalIncompleteResumeErrorReturnsExplicitFailure() {
        ZhilianService svc = mock(ZhilianService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://jobs.zhaopin.com/CC125.htm");
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        Locator dialogErr = visibleLocator("简历不完整，无法申请该职位", "el-dialog");
        when(page.locator(argThat(s -> s != null && s.contains("[role='dialog']") && s.contains("a-job-apply-workflow"))))
                .thenReturn(dialogErr);
        Locator applyBtn = visibleLocator("申请职位", "summary-plane__action");

        ZhiLian worker = new ZhiLian(svc);
        worker.setPage(page);
        worker.setConfig(new ZhilianConfig());

        ZhiLian.ApplyOutcome outcome = worker.evaluateApplyOutcome(page, applyBtn, false, null);
        assertEquals(ZhiLian.ApplyState.EXPLICIT_FAILURE, outcome.state(),
                "弹窗明确提示「简历不完整，无法申请」必须判定为明确失败");
        assertTrue(outcome.message().contains("简历不完整"));
    }

    @Test
    void stopFlagRaisedDuringScrollPreventsApplyClick() {
        ZhilianService svc = mock(ZhilianService.class);
        Page page = mock(Page.class);
        BrowserContext ctx = mock(BrowserContext.class);
        when(page.context()).thenReturn(ctx);
        when(page.url()).thenReturn("https://jobs.zhaopin.com/CC126.htm");

        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        AtomicBoolean stop = new AtomicBoolean(false);
        Locator applyBtn = visibleLocator("申请职位", "summary-plane__action");
        doAnswer(inv -> {
            // 模拟在 scrollIntoViewIfNeeded() 执行期间收到用户停止信号
            stop.set(true);
            return null;
        }).when(applyBtn).scrollIntoViewIfNeeded();
        when(page.locator("button.summary-plane__action")).thenReturn(applyBtn);

        ZhiLian worker = new ZhiLian(svc);
        worker.setPage(page);
        worker.setConfig(new ZhilianConfig());
        worker.setShouldStopCallback(stop::get);

        ZhilianJobDataEntity job = new ZhilianJobDataEntity();
        job.setId(99L);
        job.setJobId("CC126");
        job.setJobTitle("Java开发");
        job.setCompanyName("测试科技");
        job.setJobLink("https://jobs.zhaopin.com/CC126.htm");
        job.setDeliveryStatus("未投递");

        ZhiLian.SingleDeliverResult res = worker.deliverSingleJob(job);
        assertFalse(res.success());
        verify(applyBtn, times(1)).scrollIntoViewIfNeeded();
        verify(applyBtn, never()).click(any());
        verify(applyBtn, never()).click();
        verify(svc, never()).markDeliveredById(anyLong());
    }
}
