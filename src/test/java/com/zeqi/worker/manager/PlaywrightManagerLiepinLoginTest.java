package com.zeqi.worker.manager;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 猎聘登录态检测回归测试：
 * 确保登录页、空白页、无正向登录标志页绝不被误判为已登录，且只读检测绝不触发页面导航/点击副作用。
 */
class PlaywrightManagerLiepinLoginTest {

    private static Locator emptyLocator() {
        Locator loc = mock(Locator.class);
        when(loc.first()).thenReturn(loc);
        when(loc.count()).thenReturn(0);
        when(loc.isVisible(any())).thenReturn(false);
        return loc;
    }

    private static Locator visibleLocator() {
        Locator loc = mock(Locator.class);
        when(loc.first()).thenReturn(loc);
        when(loc.count()).thenReturn(1);
        when(loc.isVisible(any())).thenReturn(true);
        return loc;
    }

    @Test
    void loginPageAndBlankUrlAreNeverReportedAsLoggedIn() {
        PlaywrightManager mgr = new PlaywrightManager();
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);
        mgr.setLiepinPageForTest(page);

        when(page.url()).thenReturn("https://www.liepin.com/login");
        assertFalse(mgr.checkIfLiepinLoggedIn(), "猎聘登录页绝不能误判为已登录");

        when(page.url()).thenReturn("https://passport.liepin.com/account/v1/login");
        assertFalse(mgr.checkIfLiepinLoggedIn(), "passport 登录域绝不能误判为已登录");

        when(page.url()).thenReturn("about:blank");
        assertFalse(mgr.checkIfLiepinLoggedIn(), "空白页绝不能误判为已登录");

        // 即使处于业务域，若既无登录按钮也无正向已登录特征（如加载中/风控页），仍应保守判未登录
        when(page.url()).thenReturn("https://www.liepin.com/zhaopin/");
        assertFalse(mgr.checkIfLiepinLoggedIn(), "无正向已登录特征时应保守返回未登录");
        verify(page, never()).navigate(anyString());
        verify(page, never()).navigate(anyString(), any());
    }

    @Test
    void visibleLoginEntryReturnsFalseWithoutTriggeringNavigation() {
        PlaywrightManager mgr = new PlaywrightManager();
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        Locator visible = visibleLocator();
        when(page.url()).thenReturn("https://www.liepin.com/");
        when(page.locator(anyString())).thenReturn(empty);
        when(page.locator(argThat(s -> s != null && s.contains("#header-quick-menu-login")))).thenReturn(visible);
        mgr.setLiepinPageForTest(page);

        assertFalse(mgr.checkIfLiepinLoggedIn());
        // 纯只读检测，不能在 3 秒后台轮询中反复跳转或点击
        verify(page, never()).navigate(anyString());
        verify(page, never()).navigate(anyString(), any());
    }

    @Test
    void authenticatedBusinessPageWithUserInfoReturnsTrue() {
        PlaywrightManager mgr = new PlaywrightManager();
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        Locator visible = visibleLocator();
        when(page.url()).thenReturn("https://www.liepin.com/zhaopin/?key=Java");
        when(page.locator(anyString())).thenReturn(empty);
        when(page.locator("#header-quick-menu-user-info")).thenReturn(visible);
        mgr.setLiepinPageForTest(page);

        assertTrue(mgr.checkIfLiepinLoggedIn());
    }

    @Test
    void monitoringKeepsSessionDuringNavigationAndClearsItOnLoginRedirect() {
        PlaywrightManager mgr = new PlaywrightManager();
        Page page = mock(Page.class);
        mgr.setLiepinPageForTest(page);
        mgr.setLoginStatus("liepin", true);

        when(page.url()).thenReturn("about:blank");
        ReflectionTestUtils.invokeMethod(mgr, "checkLiepinLoginStatus", page);
        assertTrue(mgr.isLoggedIn("liepin"));

        when(page.url()).thenReturn("https://passport.liepin.com/account/v1/login");
        ReflectionTestUtils.invokeMethod(mgr, "checkLiepinLoginStatus", page);
        assertFalse(mgr.isLoggedIn("liepin"));
        verify(page, never()).navigate(anyString(), any());
    }

    @Test
    void detectsLiveNavigationWhenCachedPageUrlStaysOnLoginPageAndIgnoresEvaluateErrors() {
        PlaywrightManager mgr = new PlaywrightManager();
        Page page = mock(Page.class);
        Locator empty = emptyLocator();
        when(page.locator(anyString())).thenReturn(empty);
        mgr.setLiepinPageForTest(page);

        // Java 端缓存仍停在登录页，但浏览器实时 URL 已跳转到个人中心域 -> 必须及时识别为已登录
        when(page.url()).thenReturn("https://passport.liepin.com/account/v1/login");
        when(page.evaluate("() => window.location.href")).thenReturn("https://c.liepin.com/");
        assertTrue(mgr.checkIfLiepinLoggedIn(), "实时 window.location.href 已进入个人中心域时应识别为已登录");

        // 已登录态下页面导航切换瞬间 evaluate 抛异常 -> 判 UNKNOWN，绝不误判掉线
        mgr.setLoginStatus("liepin", true);
        when(page.evaluate("() => window.location.href")).thenThrow(new RuntimeException("Execution context was destroyed"));
        ReflectionTestUtils.invokeMethod(mgr, "checkLiepinLoginStatus", page);
        assertTrue(mgr.isLoggedIn("liepin"), "导航中求值失败应判 UNKNOWN 并保留已登录状态");
    }
}
