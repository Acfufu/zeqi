package com.zeqi.worker.manager;

import com.zeqi.application.controller.CookieController;
import com.zeqi.application.controller.PlaywrightController;
import com.zeqi.application.service.CookieService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 回归测试：
 * 1. 受控浏览器打开职位原页的域名白名单与协议安全校验；
 * 2. 扫描运行期间保存 Cookie 非阻塞立即返回，避免阻塞前端配置保存与耗尽连接池；
 * 3. PlaywrightController / CookieController 路由边界校验。
 */
class PlaywrightManagerControlledOpenAndCookieSaveTest {

    @Test
    void validatePlatformJobUrlAllowsFourRecruitmentDomainsAndRejectsUnsafeUrls() {
        var boss = PlaywrightManager.validatePlatformJobUrl("https://www.zhipin.com/job_detail/abc123.html?ka=search");
        assertEquals("boss", boss.platform());
        assertTrue(boss.normalizedUrl().startsWith("https://www.zhipin.com/job_detail/abc123.html"));

        assertEquals("zhilian", PlaywrightManager.validatePlatformJobUrl("https://jobs.zhaopin.com/CC123.htm").platform());
        assertEquals("liepin", PlaywrightManager.validatePlatformJobUrl("https://www.liepin.com/job/1968.shtml").platform());
        assertEquals("51job", PlaywrightManager.validatePlatformJobUrl("https://we.51job.com/pc/search?keyword=test").platform());

        for (String bad : new String[]{
                null,
                "",
                "   ",
                "file:///C:/Windows/System32/calc.exe",
                "javascript:alert(1)",
                "http://127.0.0.1:9527/api/health",
                "https://evil-zhipin.com/job/1",
                "https://zhipin.com.evil.com/job/1",
                "https://user:pass@www.zhipin.com/job/1",
                "https://www.zhipin.com/job/1\r\nInjected: true",
                "https://example.com/job/1"
        }) {
            assertThrows(IllegalArgumentException.class,
                    () -> PlaywrightManager.validatePlatformJobUrl(bad),
                    "非法链接应被拒绝: " + bad);
        }
    }

    @Test
    void trySaveCookiesToDbReturnsImmediatelyWhenUninitializedOrBusy() {
        PlaywrightManager mgr = new PlaywrightManager();
        assertFalse(mgr.trySaveCookiesToDb("boss", "config save"), "浏览器未初始化时应立即返回 false");

        // 模拟浏览器已运行但 Playwright 单线程正被扫描任务占用
        ReflectionTestUtils.setField(mgr, "context", mock(com.microsoft.playwright.BrowserContext.class));
        ReflectionTestUtils.setField(mgr, "browserClosed", false);
        AtomicInteger depth = (AtomicInteger) ReflectionTestUtils.getField(mgr, "playwrightQueueDepth");
        assertNotNull(depth);
        depth.incrementAndGet();
        try {
            assertTrue(mgr.isPlaywrightBusy());
            assertFalse(mgr.trySaveCookiesToDb("boss", "config save"),
                    "扫描占用 Playwright 线程期间保存 Cookie 必须非阻塞立即返回 false");
        } finally {
            depth.decrementAndGet();
        }
    }

    @Test
    void cookieControllerReturnsDeferredSuccessWhenPlaywrightIsBusy() {
        CookieService cookieService = mock(CookieService.class);
        PlaywrightManager playwrightManager = mock(PlaywrightManager.class);
        when(playwrightManager.trySaveCookiesToDb("boss", "manual save")).thenReturn(false);

        CookieController controller = new CookieController(cookieService, playwrightManager);
        var resp = controller.saveCookie("boss", "manual save");

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals(Boolean.TRUE, resp.getBody().get("success"));
        assertEquals(Boolean.TRUE, resp.getBody().get("deferred"));
        verify(playwrightManager).trySaveCookiesToDb("boss", "manual save");
    }

    @Test
    void playwrightControllerOpenUrlEnforcesLoopbackAndValidatesUrls() {
        PlaywrightManager playwrightManager = mock(PlaywrightManager.class);
        PlaywrightController controller = new PlaywrightController(playwrightManager);

        // 非本机请求拒绝
        MockHttpServletRequest remoteReq = new MockHttpServletRequest();
        remoteReq.setServerName("192.168.1.20");
        remoteReq.setRemoteAddr("192.168.1.50");
        ResponseStatusException forbidden = assertThrows(ResponseStatusException.class,
                () -> controller.openUrlInControlledBrowser(remoteReq, Map.of("url", "https://www.zhipin.com/job/1")));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());

        // 本机请求 + 非法域名 -> 400
        MockHttpServletRequest localReq = new MockHttpServletRequest();
        localReq.setServerName("127.0.0.1");
        localReq.setRemoteAddr("127.0.0.1");
        when(playwrightManager.openUrlInControlledBrowser("https://evil.com/x", "boss"))
                .thenThrow(new IllegalArgumentException("仅支持四大招聘平台"));
        var badResp = controller.openUrlInControlledBrowser(localReq, Map.of("url", "https://evil.com/x", "platform", "boss"));
        assertEquals(HttpStatus.BAD_REQUEST, badResp.getStatusCode());

        // 本机请求 + 合法 Boss 链接 -> 200
        when(playwrightManager.openUrlInControlledBrowser("https://www.zhipin.com/job_detail/1.html", "boss"))
                .thenReturn(new PlaywrightManager.OpenUrlResult(true, "boss", "CONTROLLED_HANDOFF", "ok"));
        var okResp = controller.openUrlInControlledBrowser(localReq,
                Map.of("url", "https://www.zhipin.com/job_detail/1.html", "platform", "boss"));
        assertEquals(HttpStatus.OK, okResp.getStatusCode());
        assertEquals(Boolean.TRUE, okResp.getBody().get("success"));
        assertEquals("CONTROLLED_HANDOFF", okResp.getBody().get("mode"));
    }
}
