package com.zeqi.worker.liepin;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.Response;
import com.zeqi.application.scoring.dto.PlatformExpectationModels;
import com.zeqi.worker.manager.PlaywrightManager;
import com.zeqi.worker.utils.PlatformWebReadUtils.CapturedJson;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LiepinPlatformFeedProviderTest {

    @Test
    void disagreeingPageSnapshotsAreIncremental() {
        var empty = new com.zeqi.worker.utils.PlatformFeedSnapshots.ExpectationSnapshot(List.of(), true);
        var job = new PlatformExpectationModels.DetectedExpectation("e1", "测试岗位", null, null, null, null,
                null, null, null);
        var list = new com.zeqi.worker.utils.PlatformFeedSnapshots.ExpectationSnapshot(List.of(job), true);
        var merged = LiepinPlatformFeedProvider.combinePageExpectations(List.of(empty, list));
        assertEquals(List.of(job), merged.items());
        assertFalse(merged.authoritativeComplete());
    }

    @Test
    void primaryEntryUsesResumeEditAndCapturesBatchParallelExpectations() {
        PlaywrightManager manager = mock(PlaywrightManager.class);
        Page page = mock(Page.class);
        AtomicReference<String> location = new AtomicReference<>("about:blank");
        AtomicReference<Consumer<Request>> requestFinishedListener = new AtomicReference<>();

        when(manager.isLoggedIn("liepin")).thenReturn(true);
        when(page.url()).thenAnswer(inv -> location.get());
        doAnswer(inv -> {
            requestFinishedListener.set(inv.getArgument(0));
            return null;
        }).when(page).onRequestFinished(any());
        when(page.locator(anyString())).thenReturn(mock(com.microsoft.playwright.Locator.class));
        when(page.navigate(anyString(), any(Page.NavigateOptions.class))).thenAnswer(inv -> {
            String target = inv.getArgument(0);
            location.set(target);
            if (LiepinPlatformFeedProvider.LIEPIN_RESUME_URL.equals(target) && requestFinishedListener.get() != null) {
                requestFinishedListener.get().accept(mockFinishedRequest(
                        "https://api-c.liepin.com/api-batch/parallel",
                        """
                        {"flag":1,"data":[
                          {"flag":1,"data":{"completeFlag":true}},
                          {"flag":0,"data":{"expectList":[{"jobTitle":"失败子响应不应入库"}]}},
                          {"flag":1,"data":{"resExpects":[
                            {"expectId":"lp-batch-1","jobTitle":"产品经理","dqName":"上海","salaryDesc":"20-35K"}
                          ]}}
                        ]}
                        """));
            }
            return null;
        });
        when(manager.<PlatformExpectationModels.ExpectationDetectionResult>callWithReadOnlyTab(eq("liepin"), any()))
                .thenAnswer(inv -> inv.<Function<Page, PlatformExpectationModels.ExpectationDetectionResult>>getArgument(1).apply(page));

        var result = new LiepinPlatformFeedProvider(manager).detectExpectations("liepin");
        assertEquals(PlatformExpectationModels.STATUS_SUCCESS, result.status());
        assertEquals(1, result.expectations().size());
        assertEquals("产品经理", result.expectations().getFirst().positionName());
        assertEquals("上海", result.expectations().getFirst().cityName());

        verify(page).navigate(eq("https://c.liepin.com/resume/edit"), any(Page.NavigateOptions.class));
        verify(page, times(1)).navigate(anyString(), any(Page.NavigateOptions.class));
    }

    @Test
    void notFoundOnFirstEntryExitsEarlyAndFallsBackToZhaopin() {
        PlaywrightManager manager = mock(PlaywrightManager.class);
        Page page = mock(Page.class);
        AtomicReference<String> location = new AtomicReference<>("about:blank");
        AtomicReference<Consumer<Request>> requestFinishedListener = new AtomicReference<>();

        when(manager.isLoggedIn("liepin")).thenReturn(true);
        when(page.url()).thenAnswer(inv -> location.get());
        doAnswer(inv -> {
            requestFinishedListener.set(inv.getArgument(0));
            return null;
        }).when(page).onRequestFinished(any());
        when(page.locator(anyString())).thenReturn(mock(com.microsoft.playwright.Locator.class));
        when(page.evaluate(anyString())).thenAnswer(inv -> {
            String script = inv.getArgument(0);
            if (script.contains("此页面似乎不存在")) {
                return LiepinPlatformFeedProvider.LIEPIN_RESUME_URL.equals(location.get());
            }
            return List.of();
        });
        when(page.navigate(anyString(), any(Page.NavigateOptions.class))).thenAnswer(inv -> {
            String target = inv.getArgument(0);
            location.set(target);
            if (LiepinPlatformFeedProvider.LIEPIN_ZHAOPIN_URL.equals(target) && requestFinishedListener.get() != null) {
                requestFinishedListener.get().accept(mockFinishedRequest(
                        "https://api-c.liepin.com/api/com.liepin.csearch.pc.get-valid-expect-info",
                        """
                        {"flag":1,"data":[
                          {"expectId":"lp-zp-1","expectJobTitle":"数据分析师","expectDqNames":["南宁"],"expectSalary":"10-15K"}
                        ]}
                        """));
            }
            return null;
        });
        when(manager.<PlatformExpectationModels.ExpectationDetectionResult>callWithReadOnlyTab(eq("liepin"), any()))
                .thenAnswer(inv -> inv.<Function<Page, PlatformExpectationModels.ExpectationDetectionResult>>getArgument(1).apply(page));

        var result = new LiepinPlatformFeedProvider(manager).detectExpectations("liepin");
        assertEquals(PlatformExpectationModels.STATUS_SUCCESS, result.status());
        assertEquals(1, result.expectations().size());
        assertEquals("数据分析师", result.expectations().getFirst().positionName());
        assertEquals("南宁", result.expectations().getFirst().cityName());

        verify(page).navigate(eq("https://c.liepin.com/resume/edit"), any(Page.NavigateOptions.class));
        verify(page).navigate(eq("https://www.liepin.com/zhaopin/"), any(Page.NavigateOptions.class));
        verify(page, times(2)).navigate(anyString(), any(Page.NavigateOptions.class));
    }

    @Test
    void parsesBatchMapDedicatedValidExpectInfoAndIgnoresTipsOrBanners() {
        var keyedBatch = LiepinPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://api-c.liepin.com/api-batch/parallel",
                """
                {"flag":1,"data":{
                  "com.liepin.cbp.baizhong.banner":{"flag":1,"data":{"title":"系统升级通知"}},
                  "com.liepin.csearch.pc.get-valid-expect-info":{"flag":1,"data":[
                    {"expectId":"e1","jobTitle":"电商运营","dqName":"广州","salaryDesc":"12-18K"}
                  ]}
                }}
                """));
        assertNotNull(keyedBatch);
        assertEquals(1, keyedBatch.items().size());
        assertEquals("电商运营", keyedBatch.items().getFirst().positionName());
        assertFalse(keyedBatch.authoritativeComplete());

        var singleDedicated = LiepinPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://api-c.liepin.com/api/com.liepin.csearch.pc.get-valid-expect-info",
                """
                {"flag":1,"data":{"expectId":"e2","expectJobTitle":"Java开发","dqName":"深圳","expectSalary":"25-35K"}}
                """));
        assertNotNull(singleDedicated);
        assertEquals(1, singleDedicated.items().size());
        assertEquals("Java开发", singleDedicated.items().getFirst().positionName());

        var emptyTips = LiepinPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://api-c.liepin.com/api/com.liepin.cvbusiness.rps.intention.get-intention-tips-for-c",
                "{\"flag\":1,\"data\":[],\"total\":0}"));
        assertNull(emptyTips, "提示文案接口的空数组绝不可误判为权威空求职意向");

        var bannerOnly = LiepinPlatformFeedProvider.parseExpectationResponse(new CapturedJson(
                "https://api-c.liepin.com/api-batch/parallel",
                "{\"flag\":1,\"data\":[{\"flag\":1,\"data\":{\"title\":\"欢迎使用猎聘\"}}]}"));
        assertNull(bannerOnly, "批量响应中的普通通知 title 不可误解析为求职期望");
    }

    @Test
    void detectsLoginBackUrlRedirectAndAllowsBriefSsoBounce() {
        assertTrue(LiepinPlatformFeedProvider.isLiepinLoginUrl(
                "https://www.liepin.com/?loginBackUrl=https%3A%2F%2Fc.liepin.com%2Fresume%2Fedit"));
        assertTrue(LiepinPlatformFeedProvider.isLiepinLoginUrl("https://passport.liepin.com/login"));
        assertFalse(LiepinPlatformFeedProvider.isLiepinLoginUrl("https://c.liepin.com/resume/edit"));
        assertFalse(LiepinPlatformFeedProvider.isLiepinLoginUrl("https://c.liepin.com/im/?from=passport.liepin.com"));
        assertFalse(LiepinPlatformFeedProvider.isLiepinLoginUrl("https://www.liepin.com/zhaopin/?key=java"));

        // 1. 持续停留在 loginBackUrl 登录回跳页 -> 判定为登录失效
        PlaywrightManager expiredManager = mock(PlaywrightManager.class);
        Page expiredPage = mock(Page.class);
        when(expiredManager.isLoggedIn("liepin")).thenReturn(true);
        when(expiredPage.locator(anyString())).thenReturn(mock(com.microsoft.playwright.Locator.class));
        when(expiredPage.url()).thenReturn("https://www.liepin.com/?loginBackUrl=https%3A%2F%2Fc.liepin.com%2Fresume%2Fedit");
        when(expiredManager.<PlatformExpectationModels.ExpectationDetectionResult>callWithReadOnlyTab(eq("liepin"), any()))
                .thenAnswer(inv -> inv.<Function<Page, PlatformExpectationModels.ExpectationDetectionResult>>getArgument(1).apply(expiredPage));

        var expiredRes = new LiepinPlatformFeedProvider(expiredManager).detectExpectations("liepin");
        assertEquals(PlatformExpectationModels.STATUS_NOT_LOGGED_IN, expiredRes.status());

        // 2. 冷启短暂经过 passport.liepin.com 后迅速跳回简历页 -> 不应误判登出，正常同步成功
        PlaywrightManager ssoManager = mock(PlaywrightManager.class);
        Page ssoPage = mock(Page.class);
        AtomicInteger urlCalls = new AtomicInteger(0);
        AtomicReference<Consumer<Request>> listener = new AtomicReference<>();
        when(ssoManager.isLoggedIn("liepin")).thenReturn(true);
        when(ssoPage.locator(anyString())).thenReturn(mock(com.microsoft.playwright.Locator.class));
        doAnswer(inv -> {
            listener.set(inv.getArgument(0));
            return null;
        }).when(ssoPage).onRequestFinished(any());
        when(ssoPage.url()).thenAnswer(inv -> {
            int n = urlCalls.incrementAndGet();
            if (n <= 4) return "https://passport.liepin.com/sso/check";
            if (n == 5 && listener.get() != null) {
                listener.get().accept(mockFinishedRequest(
                        "https://api-c.liepin.com/api/com.liepin.csearch.pc.get-valid-expect-info",
                        "{\"flag\":1,\"data\":{\"expectList\":[{\"expectId\":\"sso-1\",\"jobTitle\":\"运维工程师\",\"dqName\":\"北京\"}]}}"));
            }
            return "https://c.liepin.com/resume/edit";
        });
        when(ssoManager.<PlatformExpectationModels.ExpectationDetectionResult>callWithReadOnlyTab(eq("liepin"), any()))
                .thenAnswer(inv -> inv.<Function<Page, PlatformExpectationModels.ExpectationDetectionResult>>getArgument(1).apply(ssoPage));

        var ssoRes = new LiepinPlatformFeedProvider(ssoManager).detectExpectations("liepin");
        assertEquals(PlatformExpectationModels.STATUS_SUCCESS, ssoRes.status());
        assertEquals(1, ssoRes.expectations().size());
        assertEquals("运维工程师", ssoRes.expectations().getFirst().positionName());
    }

    @Test
    void filtersNoiseApiUrlsAndDomFormLabels() {
        assertFalse(LiepinPlatformFeedProvider.isExpectationCandidateResponseUrl(
                "https://statistic.liepin.com/statisticPlatform/standardTLog.json"));
        assertFalse(LiepinPlatformFeedProvider.isExpectationCandidateResponseUrl(
                "https://api-wanda.liepin.com/api/com.liepin.cbp.baizhong.op.v2-show-4pc"));
        assertFalse(LiepinPlatformFeedProvider.isExpectationCandidateResponseUrl(
                "https://api-im.liepin.com/api/com.liepin.cbp.im.get-user-info"));
        assertFalse(LiepinPlatformFeedProvider.isExpectationCandidateResponseUrl(
                "https://api-c.liepin.com/api/com.liepin.cvbusiness.rps.intention.get-intention-tips-for-c"));
        assertTrue(LiepinPlatformFeedProvider.isExpectationCandidateResponseUrl(
                "https://api-c.liepin.com/api/com.liepin.csearch.pc.get-valid-expect-info"));
        assertTrue(LiepinPlatformFeedProvider.isExpectationCandidateResponseUrl(
                "https://api-c.liepin.com/api-batch/parallel"));

        var parsed = LiepinPlatformFeedProvider.parseDomExpectationLines(List.of(
                "求职意向 必填",
                "添加求职意向",
                "期望职位",
                "增长产品经理 · 杭州 · 20-35K",
                "后端开发 ｜ 面议 ｜ 15-25K"
        ));
        assertEquals(2, parsed.size());
        assertEquals("增长产品经理", parsed.get(0).positionName());
        assertEquals("杭州", parsed.get(0).cityName());
        assertEquals("20-35K", parsed.get(0).salaryDesc());
        assertEquals("后端开发", parsed.get(1).positionName());
        assertNull(parsed.get(1).cityName());
        assertEquals("15-25K", parsed.get(1).salaryDesc());
    }

    private static Request mockFinishedRequest(String url, String body) {
        Request req = mock(Request.class);
        Response resp = mock(Response.class);
        when(req.response()).thenReturn(resp);
        when(resp.url()).thenReturn(url);
        when(resp.status()).thenReturn(200);
        when(resp.headers()).thenReturn(Map.of("content-type", "application/json;charset=UTF-8"));
        when(resp.text()).thenReturn(body);
        return req;
    }
}
