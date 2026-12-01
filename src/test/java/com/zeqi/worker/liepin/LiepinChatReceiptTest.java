package com.zeqi.worker.liepin;

import com.zeqi.application.entity.LiepinEntity;
import com.zeqi.application.service.LiepinService;
import com.zeqi.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.ElementHandle;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 猎聘三态「聊一聊」回执、卡片身份核验、安全尝试上限、推荐位隔离与滚动停止竞态离线回归测试。
 */
class LiepinChatReceiptTest {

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
    void firstEmptySearchPageContinuesButSecondEmptyPageStops() {
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        Locator pager = visibleLocator("", "");
        Locator next = visibleLocator("下一页", "ant-pagination-next");
        when(page.url()).thenReturn("https://www.liepin.com/zhaopin/");
        when(page.locator(anyString())).thenReturn(empty);
        when(page.locator(Locators.PAGINATION_BOX)).thenReturn(pager);
        when(pager.locator("li")).thenReturn(empty);
        when(pager.locator(Locators.NEXT_PAGE)).thenReturn(next);
        when(next.locator("button.ant-pagination-item-link")).thenReturn(empty);
        Liepin worker = new Liepin();
        worker.setPage(page);
        worker.setConfig(new LiepinConfig());
        worker.setLiepinService(mock(LiepinService.class));

        try (var delays = mockStatic(PlaywrightUtil.class)) {
            ReflectionTestUtils.invokeMethod(worker, "collectByKeyword", "Java", Liepin.ExecutionMode.MONITOR_SCAN, false);
        }
        verify(next).click();
        verify(page, times(2)).waitForSelector(eq(Locators.JOB_CARDS), any(Page.WaitForSelectorOptions.class));
    }

    @Test
    void detailDescriptionFallsThroughFromHeadingToBody() {
        LiepinService svc = mock(LiepinService.class);
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        String description = "负责电商短视频制作、发布与后续数据分析";
        Locator heading = visibleLocator("职位描述", "");
        Locator body = visibleLocator(description, "");
        when(page.locator(anyString())).thenReturn(empty);
        when(page.locator("dd[data-selector='job-intro-content']")).thenReturn(heading);
        when(page.locator(".job-description")).thenReturn(body);
        Liepin worker = new Liepin();
        worker.setLiepinService(svc);

        assertTrue(Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(worker, "enrichDetailFromCurrentPage", page, 42L)));
        verify(svc).updateDetailFields(42L, description, null, null, null);
    }

    @Test
    void unrelatedFavoriteToastReturnsUnconfirmedInsteadOfDelivered() {
        LiepinService svc = mock(LiepinService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://www.liepin.com/job/1968001.shtml");
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        Locator favToast = visibleLocator("收藏成功", "ant-message");
        when(page.locator(argThat(s -> s != null && s.contains(".ant-message") && !s.contains("沟通成功"))))
                .thenReturn(favToast);
        Locator chatBtn = visibleLocator("聊一聊", "ant-btn ant-btn-primary");

        Liepin worker = new Liepin();
        worker.setLiepinService(svc);
        worker.setPage(page);
        worker.setConfig(new LiepinConfig());

        Liepin.ChatOutcome outcome = worker.evaluateChatOutcome(page, chatBtn);
        assertEquals(Liepin.ChatState.UNCONFIRMED, outcome.state(),
                "无关「收藏成功」绝不能被误判为沟通成功");
    }

    @Test
    void chatHeaderOrContinueChatButtonConfirmsSuccess() {
        LiepinService svc = mock(LiepinService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://www.liepin.com/job/1968002.shtml");
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        // 场景 A：按钮自身切换为「继续聊」（模拟原 text Locator 失效 count=0，但点击前绑定的稳定 ElementHandle 读到「继续聊」）
        Locator staleBtnLocator = emptyLocator();
        ElementHandle mutatedHandle = mock(ElementHandle.class);
        when(mutatedHandle.textContent()).thenReturn("继续聊");

        Liepin worker = new Liepin();
        worker.setLiepinService(svc);
        worker.setPage(page);
        worker.setConfig(new LiepinConfig());

        assertEquals(
                Liepin.ChatState.CONFIRMED_SUCCESS,
                worker.evaluateChatOutcome(page, staleBtnLocator, mutatedHandle, null, false).state(),
                "按钮文案从「聊一聊」切换为「继续聊」后，应通过稳定 DOM 句柄准确判为 CONFIRMED_SUCCESS"
        );

        // 场景 B：本次新弹出 IM 聊天窗口头部（chatOverlayPreExisting = false）
        Locator chatHeader = visibleLocator("与 HR 沟通中", "__im_basic__header-wrap");
        when(page.locator(argThat(s -> s != null && s.contains(".__im_basic__header-wrap"))))
                .thenReturn(chatHeader);
        Locator chatBtn = visibleLocator("聊一聊", "ant-btn");
        assertEquals(
                Liepin.ChatState.CONFIRMED_SUCCESS,
                worker.evaluateChatOutcome(page, chatBtn, null, null, false).state()
        );
    }

    @Test
    void preExistingChatOverlayDoesNotMaskExplicitFailureOrFakeSuccess() {
        LiepinService svc = mock(LiepinService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://www.liepin.com/job/1968008.shtml");
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        // 页面上原本就开着旧的 IM 聊天窗
        Locator oldChatHeader = visibleLocator("历史聊天窗口", "__im_basic__header-wrap");
        when(page.locator(argThat(s -> s != null && s.contains(".__im_basic__header-wrap"))))
                .thenReturn(oldChatHeader);
        Locator chatBtn = visibleLocator("聊一聊", "ant-btn");

        Liepin worker = new Liepin();
        worker.setLiepinService(svc);
        worker.setPage(page);
        worker.setConfig(new LiepinConfig());

        // 1. 仅存在预存旧聊天窗、按钮未变且无成功 toast -> 必须判 UNCONFIRMED
        assertEquals(
                Liepin.ChatState.UNCONFIRMED,
                worker.evaluateChatOutcome(page, chatBtn, null, null, true).state(),
                "点击前已存在的旧聊天窗不得被当成本次沟通成功"
        );

        // 2. 同时弹出明确失败弹窗 -> 即使旧聊天窗存在，也必须判 EXPLICIT_FAILURE
        Locator modalErr = visibleLocator("简历不完整，请先完善简历", "ant-modal-content");
        when(page.locator(argThat(s -> s != null && s.contains(".ant-modal-content"))))
                .thenReturn(modalErr);
        assertEquals(
                Liepin.ChatState.EXPLICIT_FAILURE,
                worker.evaluateChatOutcome(page, chatBtn, null, null, true).state(),
                "明确失败弹窗绝不能被已有聊天窗掩盖"
        );
    }

    @Test
    void scopedModalResumeOrLimitErrorReturnsExplicitFailure() {
        LiepinService svc = mock(LiepinService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://www.liepin.com/job/1968003.shtml");
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        Locator modalErr = visibleLocator("今日沟通次数已用完，明日再试", "ant-modal-content");
        when(page.locator(argThat(s -> s != null && s.contains(".ant-modal-content"))))
                .thenReturn(modalErr);
        Locator chatBtn = visibleLocator("聊一聊", "ant-btn");

        Liepin worker = new Liepin();
        worker.setLiepinService(svc);
        worker.setPage(page);
        worker.setConfig(new LiepinConfig());

        Liepin.ChatOutcome outcome = worker.evaluateChatOutcome(page, chatBtn);
        assertEquals(Liepin.ChatState.EXPLICIT_FAILURE, outcome.state());
        assertTrue(outcome.message().contains("上限"));
    }

    @Test
    void recommendedJobContinueChatDoesNotTriggerFalsePreDeliveryOnDetailPage() {
        LiepinService svc = mock(LiepinService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://www.liepin.com/job/1968009.shtml");
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        // 主岗位操作区存在「聊一聊」，不存在「继续聊」；页面其他推荐区存在「继续聊」
        Locator primaryScope = mock(Locator.class);
        when(primaryScope.first()).thenReturn(primaryScope);
        when(primaryScope.count()).thenReturn(1);
        when(primaryScope.locator(anyString())).thenReturn(empty);

        Locator primaryChatBtn = visibleLocator("聊一聊", "ant-btn ant-btn-primary");
        when(primaryScope.locator("button:has-text('聊一聊')")).thenReturn(primaryChatBtn);
        when(page.locator("section.job-apply-container")).thenReturn(primaryScope);

        // 模拟全页推荐岗位区存在「继续聊」（若未限定作用域会被误判为已投递）
        Locator recContinueBtn = visibleLocator("继续聊", "ant-btn");
        when(page.locator(argThat(s -> s != null && s.contains("button:has-text('继续聊')"))))
                .thenReturn(recContinueBtn);

        Liepin worker = new Liepin();
        worker.setLiepinService(svc);
        worker.setPage(page);
        worker.setConfig(new LiepinConfig());

        LiepinEntity job = new LiepinEntity();
        job.setJobId(1968009L);
        job.setJobTitle("后端架构师");
        job.setCompName("测试科技");
        job.setJobLink("https://www.liepin.com/job/1968009.shtml");
        job.setDelivered(0);
        job.setDeliveryStatus("未投递");

        Liepin.SingleDeliverResult res = worker.deliverSingleJob(job);
        // 应点击主操作区的「聊一聊」（而不是直接误判已沟通并跳过点击），且点击后无回执返回「待核对」
        verify(primaryChatBtn, times(1)).click(any());
        verify(svc, times(1)).recordDeliverAttempt();
        verify(svc, never()).markDelivered(anyLong());
        verify(svc, never()).syncAlreadyDelivered(anyLong());
        assertFalse(res.success());
        assertEquals("待核对", res.deliveryStatus());
    }

    @Test
    void verifyKeywordInQueryStringDoesNotTriggerSecurityFalsePositive() {
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);
        when(page.url()).thenReturn("https://www.liepin.com/zhaopin/?city=020&currentPage=0&key=verify");

        Liepin worker = new Liepin();
        worker.setPage(page);
        assertFalse(worker.isSecurityOrLoginPage(page), "搜索关键词 verify 位于 query 中，绝不能误报风控");

        when(page.url()).thenReturn("https://sec.liepin.com/verify/captcha?from=search");
        assertTrue(worker.isSecurityOrLoginPage(page), "真实风控域/路径仍应准确拦截");
    }

    @Test
    void resolveVerifiedCardMatchesByJobIdAcrossReorderedDomAndSkipsMissingId() {
        Page page = mock(Page.class);
        Locator cards = mock(Locator.class);
        Locator cardMissingId = mock(Locator.class);
        Locator card203 = mock(Locator.class);
        Locator card202 = mock(Locator.class);
        Locator empty = emptyLocator();

        when(cardMissingId.locator(anyString())).thenReturn(empty);
        when(cardMissingId.getAttribute(anyString())).thenReturn(null);

        when(card203.locator(anyString())).thenReturn(empty);
        when(card203.getAttribute("data-tlg-ext")).thenReturn(null);
        when(card203.getAttribute("data-tlg-scm")).thenReturn("jobId=203");

        when(card202.locator(anyString())).thenReturn(empty);
        when(card202.getAttribute("data-tlg-ext")).thenReturn(null);
        when(card202.getAttribute("data-tlg-scm")).thenReturn("jobId=202");

        when(cards.count()).thenReturn(3);
        when(cards.nth(0)).thenReturn(cardMissingId);
        when(cards.nth(1)).thenReturn(card203);
        when(cards.nth(2)).thenReturn(card202);
        when(page.locator(Locators.JOB_CARDS)).thenReturn(cards);

        Liepin worker = new Liepin();
        worker.setPage(page);

        // 原下标 0 是缺 ID 卡片，重排后 202 位于下标 2 -> 必须定位到 card202，而不是盲点下标 0
        assertSame(card202, worker.resolveVerifiedCardForJob(0, 202L));
        // 若目标 jobId 在页面上不存在，必须返回 null 拒绝盲点
        assertNull(worker.resolveVerifiedCardForJob(0, 999L));
    }

    @Test
    void stopFlagRaisedDuringScrollPreventsChatClick() {
        LiepinService svc = mock(LiepinService.class);
        Page page = mock(Page.class);
        when(page.url()).thenReturn("https://www.liepin.com/job/1968004.shtml");

        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);

        AtomicBoolean stop = new AtomicBoolean(false);
        Locator chatBtn = visibleLocator("聊一聊", "ant-btn ant-btn-primary");
        doAnswer(inv -> {
            stop.set(true);
            return null;
        }).when(chatBtn).scrollIntoViewIfNeeded();
        when(page.locator("button:has-text('聊一聊')")).thenReturn(chatBtn);

        Liepin worker = new Liepin();
        worker.setLiepinService(svc);
        worker.setPage(page);
        worker.setConfig(new LiepinConfig());
        worker.setShouldStopCallback(stop::get);

        LiepinEntity job = new LiepinEntity();
        job.setJobId(1968004L);
        job.setJobTitle("Java 架构师");
        job.setCompName("测试科技");
        job.setJobLink("https://www.liepin.com/job/1968004.shtml");
        job.setDelivered(0);
        job.setDeliveryStatus("未投递");

        Liepin.SingleDeliverResult res = worker.deliverSingleJob(job);
        assertFalse(res.success());
        verify(chatBtn, times(1)).scrollIntoViewIfNeeded();
        verify(chatBtn, never()).click(any());
        verify(chatBtn, never()).click();
        verify(svc, never()).markDelivered(anyLong());
        verify(svc, never()).recordDeliverAttempt();
    }
}
